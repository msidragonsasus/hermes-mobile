"""Encrypted manaba login credentials, stored outside SQLite and all exports.

Production keys come from systemd's credential directory (career-key). No
fallback key in source, config, database, or mobile drafts.
"""
import errno
import json
import os
import stat
import struct
import tempfile
from pathlib import Path

from .store import PlanError


def credential_permissions(info, uid, gid, acl=None):
    """Accept private files or systemd's root-owned, service-user-only ACL."""
    if not stat.S_ISREG(info.st_mode):
        return False
    mode = stat.S_IMODE(info.st_mode)
    if mode in {0o400, 0o600}:
        return info.st_uid in {0, uid}
    if mode != 0o440 or info.st_uid != 0:
        return False
    if acl is None:
        return info.st_gid == gid
    if len(acl) != 44 or struct.unpack_from("<I", acl)[0] != 2:
        return False
    entries = list(struct.iter_unpack("<HHI", acl[4:]))
    undefined = 0xffffffff
    expected = {
        (1, 4, undefined),
        (2, 4, uid),
        (4, 0, undefined),
        (16, 4, undefined),
        (32, 0, undefined),
    }
    return len(entries) == len(expected) and set(entries) == expected


def credential_acl(path):
    try:
        return os.getxattr(path, "system.posix_acl_access", follow_symlinks=False)
    except OSError as error:
        if error.errno in {errno.ENODATA, errno.ENOTSUP}:
            return None
        raise


class ManabaCredentialStore:
    def __init__(self, home, *, key=None):
        self.root = Path(home) / "today_home"
        self.path = self.root / "manaba-credentials.sealed"
        self._explicit_key = key

    def _cipher(self):
        try:
            from cryptography.fernet import Fernet
            key = self._explicit_key
            if key is None:
                credentials = os.environ.get("CREDENTIALS_DIRECTORY")
                if not credentials:
                    raise OSError("Credential directory unavailable")
                key_path = Path(credentials) / "career-key"
                if key_path.is_symlink() or (
                    os.name != "nt"
                    and not credential_permissions(
                        key_path.stat(),
                        os.geteuid(),
                        os.getegid(),
                        credential_acl(key_path),
                    )
                ):
                    raise OSError("Credential permissions")
                key = key_path.read_bytes().strip()
            return Fernet(key)
        except (ImportError, OSError, ValueError):
            raise PlanError("secret_store_unavailable", 503) from None

    def has_credentials(self):
        try:
            return (
                not self.root.is_symlink()
                and not self.path.is_symlink()
                and self.path.is_file()
                and (os.name == "nt" or not (self.path.stat().st_mode & 0o077))
            )
        except OSError:
            return False

    def write(self, manaba_url, login_id, password):
        if (
            not isinstance(manaba_url, str)
            or not manaba_url
            or not isinstance(login_id, str)
            or not 1 <= len(login_id) <= 500
            or not isinstance(password, str)
            or not 1 <= len(password) <= 2000
        ):
            raise PlanError("invalid_manaba_credentials")
        cipher = self._cipher()
        payload = json.dumps(
            {"manaba_url": manaba_url, "login_id": login_id, "password": password},
            ensure_ascii=False,
            separators=(",", ":"),
        ).encode("utf-8")
        temporary = None
        try:
            if self.root.is_symlink():
                raise OSError("Root symlink")
            self.root.mkdir(mode=0o700, parents=True, exist_ok=True)
            if os.name != "nt" and self.root.stat().st_mode & 0o077:
                raise OSError("Private directory permissions")
            if self.path.is_symlink():
                raise OSError("Credential symlink")
            token = cipher.encrypt(payload)
            fd, temporary = tempfile.mkstemp(prefix=".manaba-cred-", dir=self.root)
            with os.fdopen(fd, "wb") as stream:
                stream.write(token)
                stream.flush()
                os.fsync(stream.fileno())
            os.replace(temporary, self.path)
            temporary = None
        except OSError:
            raise PlanError("secret_save_failed", 503) from None
        finally:
            if temporary:
                Path(temporary).unlink(missing_ok=True)

    def read(self):
        try:
            if self.root.is_symlink() or self.path.is_symlink():
                raise OSError("Credential symlink")
            if not self.path.exists():
                raise PlanError("credentials_required", 409)
            if not self.path.is_file() or self.path.stat().st_size > 2 * 1024 * 1024:
                raise OSError("Invalid credential file")
            if os.name != "nt" and self.path.stat().st_mode & 0o077:
                raise OSError("Credential permissions")
            encrypted = self.path.read_bytes()
        except PlanError:
            raise
        except OSError:
            raise PlanError("secret_unavailable", 503) from None

        cipher = self._cipher()
        from cryptography.fernet import InvalidToken
        try:
            data = json.loads(cipher.decrypt(encrypted))
            if (
                not isinstance(data, dict)
                or not isinstance(data.get("manaba_url"), str)
                or not data["manaba_url"]
                or not isinstance(data.get("login_id"), str)
                or not 1 <= len(data["login_id"]) <= 500
                or not isinstance(data.get("password"), str)
                or not 1 <= len(data["password"]) <= 2000
            ):
                raise ValueError("Malformed credential payload")
            return data
        except (ValueError, InvalidToken):
            raise PlanError("secret_unavailable", 503) from None

    def delete(self):
        if not self.root.is_symlink() and not self.path.is_symlink() and self.path.is_file():
            self.path.unlink()

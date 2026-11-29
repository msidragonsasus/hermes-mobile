import RFB from "./core/rfb.js";
import KeyTable from "./core/input/keysym.js";
import keysyms from "./core/input/keysymdef.js";
import { initLogging } from "./core/util/logging.js";

initLogging("none");

const host = window.BotScreenHost;
const keyboard = document.getElementById("keyboard");
const ALLOWED_BUTTONS = new Set([0x1, 0x2, 0x4]);
const SPECIAL_KEYS = {
    Backspace: KeyTable.XK_BackSpace,
    Enter: KeyTable.XK_Return,
    Tab: KeyTable.XK_Tab,
    Escape: KeyTable.XK_Escape,
    ArrowLeft: KeyTable.XK_Left,
    ArrowRight: KeyTable.XK_Right,
    ArrowUp: KeyTable.XK_Up,
    ArrowDown: KeyTable.XK_Down,
    Delete: KeyTable.XK_Delete,
};
const channel = {
    binaryType: "arraybuffer",
    protocol: "",
    readyState: WebSocket.CONNECTING,
    onopen: null,
    onclose: null,
    onmessage: null,
    onerror: null,
    send(bytes) {
        host.send(btoa(String.fromCharCode(...bytes)));
    },
    close() {
        if (this.readyState === WebSocket.CLOSED) return;
        this.readyState = WebSocket.CLOSED;
        host.failed();
    },
};

const rfb = new RFB(document.getElementById("screen"), channel, { shared: true });
rfb.viewOnly = true;
rfb.focusOnClick = false;
rfb.scaleViewport = true;
rfb.resizeSession = false;
rfb.addEventListener("connect", () => host.connected());
rfb.addEventListener("disconnect", () => host.failed());
rfb.addEventListener("credentialsrequired", () => host.failed());

const pointer = { x: 0, y: 0, ready: false };
let heldButtons = 0;
let ctrlModifier = false;

function clamp(value, min, max) {
    return Math.min(max, Math.max(min, value));
}

function setCtrlState(active) {
    const next = Boolean(active) && !rfb.viewOnly;
    if (ctrlModifier === next) return;
    ctrlModifier = next;
    if (host && typeof host.ctrlChanged === "function") {
        host.ctrlChanged(ctrlModifier);
    }
}

function ensurePointer() {
    const fbWidth = rfb._fbWidth || 0;
    const fbHeight = rfb._fbHeight || 0;
    if (fbWidth <= 0 || fbHeight <= 0) return false;
    if (!pointer.ready) {
        pointer.x = Math.round(fbWidth / 2);
        pointer.y = Math.round(fbHeight / 2);
        pointer.ready = true;
    } else {
        pointer.x = clamp(pointer.x, 0, fbWidth - 1);
        pointer.y = clamp(pointer.y, 0, fbHeight - 1);
    }
    return true;
}

function canvasPoint() {
    const display = rfb._display;
    const scale = display && display._scale ? display._scale : 1;
    const vp = display && display._viewportLoc ? display._viewportLoc : { x: 0, y: 0 };
    return {
        x: (pointer.x - vp.x) * scale,
        y: (pointer.y - vp.y) * scale,
    };
}

function syncVisualCursor() {
    if (rfb.viewOnly || !pointer.ready || !rfb._canvas || !rfb._cursor) return;
    const fbWidth = rfb._fbWidth || 0;
    const fbHeight = rfb._fbHeight || 0;
    if (fbWidth <= 0 || fbHeight <= 0) return;
    const rect = rfb._canvas.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) return;
    const clientX = rect.left + (pointer.x / fbWidth) * rect.width;
    const clientY = rect.top + (pointer.y / fbHeight) * rect.height;
    rfb._cursor._handleMouseMove({ target: rfb._canvas, clientX, clientY });
}

function syncPointerFromClient(clientX, clientY) {
    const fbWidth = rfb._fbWidth || 0;
    const fbHeight = rfb._fbHeight || 0;
    if (!rfb._canvas || fbWidth <= 0 || fbHeight <= 0) return;
    const rect = rfb._canvas.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) return;
    pointer.x = clamp(Math.round(((clientX - rect.left) / rect.width) * fbWidth), 0, fbWidth - 1);
    pointer.y = clamp(Math.round(((clientY - rect.top) / rect.height) * fbHeight), 0, fbHeight - 1);
    pointer.ready = true;
}

function canControlDesktop() {
    return !rfb.viewOnly && rfb._rfbConnectionState === "connected";
}

function sendKeyWithOptionalCtrl(keysym, code, forceCtrl) {
    if (!keysym || !canControlDesktop()) return;
    const useCtrl = Boolean(forceCtrl) || ctrlModifier;
    if (useCtrl) setCtrlState(false);
    if (useCtrl) rfb.sendKey(KeyTable.XK_Control_L, "ControlLeft", true);
    rfb.sendKey(keysym, code, true);
    rfb.sendKey(keysym, code, false);
    if (useCtrl) rfb.sendKey(KeyTable.XK_Control_L, "ControlLeft", false);
}

if (rfb._canvas) {
    const syncGesture = event => {
        if (!event || !event.detail) return;
        const type = event.detail.type;
        if (type === "onetap" || type === "twotap" || type === "threetap" || type === "drag" || type === "longpress") {
            syncPointerFromClient(event.detail.clientX, event.detail.clientY);
        }
    };
    rfb._canvas.addEventListener("gesturestart", syncGesture);
    rfb._canvas.addEventListener("gesturemove", syncGesture);
    if (typeof ResizeObserver !== "undefined") {
        new ResizeObserver(() => syncVisualCursor()).observe(rfb._canvas);
    }
}

window.hermesBotScreen = {
    receive(frames) {
        if (channel.readyState !== WebSocket.OPEN) return false;
        for (const frame of frames) {
            const bytes = Uint8Array.from(atob(frame), character => character.charCodeAt(0));
            channel.onmessage({ data: bytes.buffer });
            if (channel.readyState !== WebSocket.OPEN) return false;
        }
        return true;
    },
    control(allowed) {
        if (!allowed) {
            if (heldButtons !== 0 && pointer.ready && canControlDesktop()) {
                const pos = canvasPoint();
                rfb._handleMouseButton(pos.x, pos.y, 0);
            }
            heldButtons = 0;
            setCtrlState(false);
            rfb.showDotCursor = false;
            if (rfb._cursor) rfb._cursor._hideCursor();
            rfb.viewOnly = true;
            keyboard.value = "";
            keyboard.blur();
            return;
        }
        rfb.viewOnly = false;
        rfb.showDotCursor = true;
        if (ensurePointer()) syncVisualCursor();
    },
    focusKeyboard() {
        if (rfb.viewOnly) return false;
        keyboard.focus({ preventScroll: true });
        return document.activeElement === keyboard;
    },
    blurKeyboard() {
        keyboard.value = "";
        keyboard.blur();
    },
    pointerMove(dx, dy) {
        if (!canControlDesktop() || !Number.isFinite(dx) || !Number.isFinite(dy)) return;
        if (!ensurePointer()) return;
        const scale = Math.max(0.75, (rfb._fbWidth || 0) / 1440);
        pointer.x = clamp(Math.round(pointer.x + dx * scale), 0, rfb._fbWidth - 1);
        pointer.y = clamp(Math.round(pointer.y + dy * scale), 0, rfb._fbHeight - 1);
        const pos = canvasPoint();
        rfb._handleMouseMove(pos.x, pos.y);
        syncVisualCursor();
    },
    pointerButton(button, down) {
        if (!canControlDesktop() || !ALLOWED_BUTTONS.has(button) || !ensurePointer()) return;
        heldButtons = down ? (heldButtons | button) : (heldButtons & ~button);
        syncVisualCursor();
        const pos = canvasPoint();
        rfb._handleMouseButton(pos.x, pos.y, heldButtons);
    },
    pointerClick(button) {
        if (!canControlDesktop() || !ALLOWED_BUTTONS.has(button) || !ensurePointer()) return;
        syncVisualCursor();
        const pos = canvasPoint();
        rfb._handleMouseButton(pos.x, pos.y, heldButtons | button);
        rfb._handleMouseButton(pos.x, pos.y, heldButtons & ~button);
    },
    pointerScroll(dxSteps, dySteps) {
        if (!canControlDesktop() || !ensurePointer()) return;
        const clampedX = clamp(Math.trunc(dxSteps) || 0, -12, 12);
        const clampedY = clamp(Math.trunc(dySteps) || 0, -12, 12);
        if (clampedX === 0 && clampedY === 0) return;
        syncVisualCursor();
        const pos = canvasPoint();
        const sendSteps = (count, bit) => {
            for (let i = 0; i < count; i++) {
                rfb._handleMouseButton(pos.x, pos.y, heldButtons | bit);
                rfb._handleMouseButton(pos.x, pos.y, heldButtons);
            }
        };
        if (clampedY < 0) sendSteps(-clampedY, 1 << 3);
        else if (clampedY > 0) sendSteps(clampedY, 1 << 4);
        if (clampedX < 0) sendSteps(-clampedX, 1 << 5);
        else if (clampedX > 0) sendSteps(clampedX, 1 << 6);
    },
    setCtrl(active) {
        setCtrlState(active);
    },
    sendSpecialKey(name, forceCtrl = false) {
        const keysym = SPECIAL_KEYS[name];
        if (!keysym || !canControlDesktop()) return;
        sendKeyWithOptionalCtrl(keysym, name, forceCtrl);
    },
    background(css) {
        rfb.background = css;
    },
};

let composing = false;
function sendText() {
    const text = keyboard.value;
    keyboard.value = "";
    if (!canControlDesktop()) return;
    let first = true;
    for (const character of text) {
        if (character === "\n") {
            sendKeyWithOptionalCtrl(KeyTable.XK_Return, "Enter", false);
        } else if (first && ctrlModifier) {
            const normalized = character >= "A" && character <= "Z" ? character.toLowerCase() : character;
            sendKeyWithOptionalCtrl(keysyms.lookup(normalized.codePointAt(0)), null, true);
        } else {
            rfb.sendKey(keysyms.lookup(character.codePointAt(0)));
        }
        first = false;
    }
}

keyboard.addEventListener("compositionstart", () => { composing = true; });
keyboard.addEventListener("compositionend", () => {
    composing = false;
    sendText();
});
keyboard.addEventListener("input", event => {
    if (composing || event.isComposing || !canControlDesktop()) return;
    if (event.inputType === "deleteContentBackward") {
        sendKeyWithOptionalCtrl(KeyTable.XK_BackSpace, "Backspace", false);
    } else {
        sendText();
    }
});
keyboard.addEventListener("keydown", event => {
    if (composing || event.isComposing || !canControlDesktop()) return;
    if (!(event.key in SPECIAL_KEYS)) return;
    event.preventDefault();
    sendKeyWithOptionalCtrl(SPECIAL_KEYS[event.key], event.code || event.key, false);
});

channel.readyState = WebSocket.OPEN;
channel.onopen();
host.ready();

"""Ordinary Career tools shared by main Chat and reviewed specialist App access."""
import json

from .store import CareerError, Store


def register_career_tools(register, store_factory=Store, proposal_store_factory=Store, *, proposal_kinds=None, writable=True):
    def read(args, **kwargs):
        from .context_bundle import constraints, filter_entities, source_work
        from .shared import current_state
        store = store_factory()
        snapshot = store.snapshot()
        purpose = args.get("purpose", "operations")
        with store.connect() as db:
            state = current_state(store, db)
            policy = constraints(store.meta(db, "jobhunt_context_bundle"), purpose,
                                 store.meta(db, "jobhunt_context_status", {"state": "not_imported"}))
        kind, entity_id = args.get("kind"), args.get("id")
        entities = [e for e in snapshot["entities"] if (not kind or e["kind"] == kind) and (not entity_id or e["id"] == entity_id)]
        entities = filter_entities(entities, policy["blocked_ids"])
        # Keep correction/uncertainty explicit; submitted documents are history, never fact evidence.
        return json.dumps({"context_constraints": policy, "entities": entities, "source_work": source_work(state),
            "sync": snapshot["sync"], "policy": (
            "本人の表現と訂正を優先。未確認・推測・モデル要約を本人事実にしない。"
            "相談では一つの質問から進め、仕上げの依頼で本文を作る。"
            "SUPERSEDED/needs_reviewの情報は現行の根拠に使わない。"
            "context_constraintsのgeneration_guardsを先に適用し、blocked_idsを根拠に使わない。"
            "external_generation_allowedがfalseならES・面接回答・企業別推薦を作らない。"
            "提出済み文書は履歴。変更はcareer_proposeで提案し、Mobileで本人が差分を確認して保存する。")}, ensure_ascii=False)

    def propose(args, **kwargs):
        try:
            if proposal_kinds is not None and args.get("kind") not in proposal_kinds:
                raise CareerError("invalid_proposal", "対象への保存案は作成できません。")
            return json.dumps(proposal_store_factory().propose(args), ensure_ascii=False)
        except CareerError as error:
            return json.dumps({"error": error.code}, ensure_ascii=False)

    register(name="career_read", toolset="career", handler=read, schema={
        "name": "career_read", "description": "就活情報を版・出典・不確実性とともに読む。",
        "parameters": {"type": "object", "properties": {"kind": {"type": "string"}, "id": {"type": "string"},
                                                        "purpose": {"type": "string", "enum": ["operations", "exploration", "strategy", "creation", "practice"]}}}})
    if writable:
        register(name="career_propose", toolset="career", handler=propose, schema={
            "name": "career_propose", "description": "保存前の差分案を作る。ユーザーによるMobile上の確認が必要。",
            "parameters": {"type": "object", "required": ["kind", "id", "expected_version", "operation_id", "data", "reason"],
                           "properties": {"kind": {"type": "string"}, "id": {"type": "string"},
                                          "expected_version": {"type": "integer"}, "operation_id": {"type": "string"},
                                          "data": {"type": "object"}, "reason": {"type": "string"}}}})

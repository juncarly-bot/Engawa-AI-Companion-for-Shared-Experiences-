"""Public model protocol v1 (Astra public interface, v4 pass-through of optional EVENT_SCHEMA fields)."""
import json, sys
_OPT = ("state", "expires_at", "source", "event_type", "confidence", "supersedes_event_id", "entity_ids", "evidence_ids", "session_id")


def request(events, q):
    visible = [e for e in events if e['available_ms'] <= q['now_ms'] and e['media_ms'] <= q['cap_ms']]
    visible.sort(key=lambda e: (e['available_ms'], e['id']))
    out = []
    for e in visible:
        d = {k: e[k] for k in ('id', 'available_ms', 'media_ms', 'modality', 'text')}
        for k in _OPT:
            if k in e: d[k] = e[k]
        out.append(d)
    return dict(qid=q['qid'], text=q['text'], now_ms=q['now_ms'], cap_ms=q['cap_ms'], events=out)


def serve(predict):
    for line in sys.stdin:
        if not line.strip():
            continue
        x = json.loads(line)
        answer, ids = predict(x)
        print(json.dumps(dict(qid=x['qid'], answer=answer, ids=ids), ensure_ascii=False), flush=True)


if __name__ == '__main__':
    serve(lambda x: (None, []))

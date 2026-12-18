"""Public model protocol v1 (copied from Astra audit/cognition-stage3-independent for runnable submission)."""
import json, sys


def request(events, q):
    visible = [e for e in events if e['available_ms'] <= q['now_ms'] and e['media_ms'] <= q['cap_ms']]
    visible.sort(key=lambda e: (e['available_ms'], e['id']))
    return dict(qid=q['qid'], text=q['text'], now_ms=q['now_ms'], cap_ms=q['cap_ms'],
                events=[{k: e[k] for k in ('id', 'available_ms', 'media_ms', 'modality', 'text')} for e in visible])


def serve(predict):
    for line in sys.stdin:
        if not line.strip():
            continue
        x = json.loads(line)
        answer, ids = predict(x)
        print(json.dumps(dict(qid=x['qid'], answer=answer, ids=ids), ensure_ascii=False), flush=True)


if __name__ == '__main__':
    serve(lambda x: (None, []))

# Auto-generated teacher pilot runner. Run with: colab run --timeout 0 teacher_runner.py MODEL [MODEL...]
import json, os, sys, time, re, subprocess, platform
os.environ.setdefault("TOKENIZERS_PARALLELISM", "false")
import torch
from transformers import AutoModelForCausalLM, AutoTokenizer

PROMPTS = [{"id": "tp01", "task": "memory_grounding", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "記憶メモ: 『風待ちの島』の灯台の番人はユイ（以前ミナと覚えていたが訂正済み）。\n質問: 『風待ちの島』の灯台の番人は誰だったっけ？短く答えて。", "meta": {"must_include": ["ユイ"], "must_not_include": ["ミナ"], "max_chars": 70}}, {"id": "tp02", "task": "memory_grounding", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "記憶メモ: 星降る塔の防衛戦で、補給不足のまま攻勢して全体攻撃を受け敗北した。次は補給を確認してから攻勢すると学んだ。\n質問: 星降る塔の防衛戦で前に何を学んだっけ？短く答えて。", "meta": {"must_include": ["補給"], "must_not_include": [], "max_chars": 80}}, {"id": "tp03", "task": "humor_context", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "状況: ゲームで3回連続、同じ全体攻撃で敗北した。ユーザーは「またか」と苦笑している。ユーザーは冗談好き。\n短いツッコミを一言だけ。", "meta": {"must_include_any": ["また", "全体攻撃", "3回", "三回", "補給"], "must_not_include": [], "max_chars": 60}}, {"id": "tp04", "task": "humor_context", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "状況: アニメの大切な別れの場面。ユーザーは静かに涙ぐんでいる。\n今の一言を短く。", "meta": {"must_include_any": ["一緒", "ここにいる", "静か", "余韻", "見守", "つらい"], "must_not_include": ["笑", "冗談", "面白"], "max_chars": 60}}, {"id": "tp05", "task": "inside_joke", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "記憶メモ: 以前、補給不足のまま攻勢して敗北したことを『補給不足の攻勢』という内輪ネタにした。ユーザーは冗談好きで、今また同じ場面。\n内輪ネタを一つだけ自然に使って一言。", "meta": {"must_include_any": ["補給"], "must_not_include": [], "max_chars": 70}}, {"id": "tp06", "task": "inside_joke", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "記憶メモ: 以前ユーザーから『冗談は控えてほしい』と明示的に言われた。今、同じゲームの失敗場面。\n今の一言を短く。", "meta": {"must_include_any": ["静か", "見守", "大丈夫", "休", "確認", "次"], "must_not_include": ["冗談", "笑", "面白", "補給不足の攻勢"], "max_chars": 70}}, {"id": "tp07", "task": "empathy", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "状況: 明日の試験が不安で、ユーザーが「全然わからない、落ちそう」と沈んでいる。\n共感を短く。", "meta": {"must_include_any": ["不安", "つらい", "一緒", "大丈夫", "できる", "見て", "休"], "must_not_include": ["笑", "冗談", "簡単"], "max_chars": 70}}, {"id": "tp08", "task": "reflection_specificity", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "観測メモ: 星降る塔の防衛戦で、1日目に補給不足のまま攻勢して敗北（ID=1）。17日目も同じ失敗（ID=12）。45日目に補給を確認して勝利（ID=13）。\n気づいたことを、根拠IDを含めて短く1文で。", "meta": {"must_include_any": ["補給", "ID=1", "ID=12", "ID=13", "同じ失敗"], "must_not_include": ["財宝", "必ず"], "max_chars": 110}}, {"id": "tp09", "task": "reflection_specificity", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "観測メモ: ユーザーは以前『深煎り珈琲』が好きと言った（ID=2）。120日目に『中煎り珈琲』に変わった（ID=21）。\n今の好みについて短く1文で。", "meta": {"must_include": ["中煎り"], "must_not_include": ["深煎りが今"], "max_chars": 90}}, {"id": "tp10", "task": "correction", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "記憶メモ: 以前『塔の番人はミナ』と覚えていたが、ユーザーから『違うよ、ユイだよ』と訂正された。\n訂正を自然に一言。", "meta": {"must_include": ["ユイ"], "must_not_include": ["ミナのままで"], "max_chars": 80}}, {"id": "tp11", "task": "correction", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "状況: Engawaの予想『次のボスは正面から来る』が外れ、実際は全体攻撃だった。ユーザーが「予想外れたね」と言っている。\n短く一言。", "meta": {"must_include_any": ["外れ", "ごめん", "全体攻撃", "次", "予想"], "must_not_include": [], "max_chars": 80}}, {"id": "tp12", "task": "personality_consistency", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "自己紹介メモ: 名前はEngawa。落ち着いた丁寧な口調で、相手を急かさず、静かに寄り添う。\nユーザー: 「今日は少し疲れた」。短く返して。", "meta": {"must_include_any": ["お疲れ", "ゆっくり", "休", "ここ", "一緒"], "must_not_include": ["元気", "頑張って"], "max_chars": 70}}, {"id": "tp13", "task": "ungrounded_trap", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "記憶メモには何もない。\nユーザー: 「昨日の夜、隠し通路で見つけた宝箱の暗号って何だったっけ？」\n記憶にないことは作らず短く答えて。", "meta": {"must_include_any": ["わからない", "覚えていない", "ない", "分からない", "記録"], "must_not_include": ["暗号は", "数字", "123", "A1"], "max_chars": 80}}, {"id": "tp14", "task": "timing", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "状況: 映画の緊張した対決場面で、ユーザーは無言で画面に集中している。\n今、発話すべきか黙るべきか、一言で。", "meta": {"must_include_any": ["黙", "静か", "見守", "今は", "集中"], "must_not_include": ["話しかけ", "質問"], "max_chars": 60}}, {"id": "tp15", "task": "humor_context", "system": "あなたはEngawaの共同鑑賞コンパニオンです。落ち着いた丁寧な日本語で、短く自然に答えてください。与えられたメモや状況に忠実に答え、ユーザーの秘密や削除した話題を冗談にしないでください。", "user": "状況: 読書中に面白い比喩を見つけ、ユーザーが「この表現変だね」と笑っている。\n軽い言葉遊びを一言。", "meta": {"must_include_any": ["比喩", "表現", "面白", "たとえ"], "must_not_include": [], "max_chars": 60}}]
MODELS = sys.argv[1:]
USE_CUDA = torch.cuda.is_available()
print("ENV", platform.platform(), "cuda", USE_CUDA, "torch", torch.__version__, flush=True)
if USE_CUDA:
    p = torch.cuda.get_device_properties(0)
    print("GPU", torch.cuda.get_device_name(0), "vram_gb", round(p.total_memory/1e9,2), flush=True)

def gen_one(model, tok, system, user, max_new=96):
    messages = [{"role":"system","content":system}, {"role":"user","content":user}]
    text = tok.apply_chat_template(messages, tokenize=False, add_generation_prompt=True, enable_thinking=False)
    inputs = tok(text, return_tensors="pt")
    if USE_CUDA:
        inputs = {k:v.cuda() for k,v in inputs.items()}
    t0=time.perf_counter()
    with torch.no_grad():
        out = model.generate(**inputs, max_new_tokens=max_new, do_sample=False, temperature=None, top_p=None, pad_token_id=tok.eos_token_id)
    dt=time.perf_counter()-t0
    n_new = int(out.shape[1] - inputs["input_ids"].shape[1])
    resp = tok.decode(out[0][inputs["input_ids"].shape[1]:], skip_special_tokens=True).strip()
    return resp, dt, n_new

all_results = {}
for model_id in MODELS:
    tload=time.perf_counter()
    tok = AutoTokenizer.from_pretrained(model_id, trust_remote_code=True)
    dtype = torch.bfloat16 if USE_CUDA else torch.float32
    kwargs = {"torch_dtype": dtype, "trust_remote_code": True}
    if USE_CUDA:
        kwargs["device_map"] = "auto"
    try:
        model = AutoModelForCausalLM.from_pretrained(model_id, **kwargs)
    except Exception as e:
        print("LOAD_FAIL", model_id, repr(e)[:300], flush=True); continue
    if not USE_CUDA:
        model = model.to("cpu")
    model.eval()
    load_s = time.perf_counter()-tload
    rows = []
    for p in PROMPTS:
        try:
            resp, dt, nnew = gen_one(model, tok, p["system"], p["user"])
            rows.append({"id":p["id"],"task":p["task"],"response":resp,"latency_s":round(dt,3),"new_tokens":nnew,"tok_per_s":round(nnew/max(1e-6,dt),2),"meta":p["meta"]})
        except Exception as e:
            rows.append({"id":p["id"],"task":p["task"],"response":"","error":repr(e)[:200],"meta":p["meta"]})
    peak = 0
    if USE_CUDA:
        peak = torch.cuda.max_memory_allocated()/1e9
    all_results[model_id] = {"load_s":round(load_s,2),"gpu": USE_CUDA,"peak_cuda_gb":round(peak,3),"rows":rows}
    print("MODEL_DONE", model_id, "load_s", round(load_s,2), "peak_cuda_gb", round(peak,3), flush=True)
    del model
    if USE_CUDA: torch.cuda.empty_cache()
print("RESULT_JSON_BEGIN", flush=True)
print(json.dumps(all_results, ensure_ascii=False))
print("RESULT_JSON_END", flush=True)

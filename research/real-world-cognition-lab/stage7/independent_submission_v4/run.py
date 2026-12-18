"""Runnable Stage-7 independent evaluation submission v4.
Usage: python run.py < requests.jsonl > responses.jsonl
Pure standard library; predict() has no file/network/log/state access."""
import json, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
import interface
from predict import predict

if __name__ == "__main__":
    interface.serve(predict)

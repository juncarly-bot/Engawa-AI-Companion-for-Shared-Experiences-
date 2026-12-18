"""Runnable independent-evaluation submission entry point.
Usage: python run.py < requests.jsonl > responses.jsonl
No file/network access inside predict; standard library only."""
import json, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
import interface
from predict import predict

if __name__ == "__main__":
    interface.serve(predict)

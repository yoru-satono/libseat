"""Loopback provider fixtures for DeepSeek and Gemini wire contracts."""

import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from sys import argv


class ModelStub(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_POST(self):
        try:
            if self.headers.get("Transfer-Encoding") == "chunked":
                chunks = []
                while size := int(self.rfile.readline().split(b";", 1)[0], 16):
                    chunks.append(self.rfile.read(size))
                    self.rfile.read(2)
                self.rfile.readline()
                payload = b"".join(chunks)
            else:
                payload = self.rfile.read(int(self.headers["Content-Length"]))
            body = json.loads(payload)
            if self.path.split("?")[0].endswith("/chat/completions"):
                self.deepseek(body)
            elif ":streamGenerateContent" in self.path:
                self.gemini(body)
            else:
                self.send_error(404)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def stream(self):
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()

    def event(self, value):
        wire = value if isinstance(value, str) else json.dumps(value, ensure_ascii=False)
        self.wfile.write(("data: " + wire + "\n\n").encode())
        self.wfile.flush()

    @staticmethod
    def requested(text):
        if text.startswith("tools:"):
            return json.loads(text.removeprefix("tools:"))
        if text == "exhaust model rounds":
            return [["listLibraries", {}]]
        if text == "exhaust tool calls":
            return [["listLibraries", {}]] * 5
        if "libraries" in text.lower():
            return [["listLibraries", {}]]
        return []

    def deepseek(self, body):
        messages = body["messages"]
        user = next(item["content"] for item in reversed(messages) if item["role"] == "user")

        def chunk(delta=None, finish=None, usage=None):
            choices = [] if delta is None else [{"index": 0, "delta": delta, "finish_reason": finish}]
            frame = {"id": "fixture", "object": "chat.completion.chunk", "created": 1, "model": "deepseek-flash", "choices": choices}
            if usage:
                frame["usage"] = {"prompt_tokens": usage[0], "completion_tokens": usage[1], "total_tokens": sum(usage)}
            self.event(frame)

        if user == "upstream failure":
            self.send_error(503)
            return
        self.stream()
        if messages[-1]["role"] == "tool" and user not in {"exhaust model rounds", "exhaust tool calls"}:
            chunk({"role": "assistant", "content": "Verified "})
            chunk({"content": "answer."}, "stop", (20, 4))
        elif calls := self.requested(user):
            for index, (tool, arguments) in enumerate(calls):
                payload = json.dumps(arguments)
                split = max(1, len(payload) // 2)
                chunk({"role": "assistant", "tool_calls": [{"index": index, "id": f"tool-{index}", "type": "function",
                    "function": {"name": tool, "arguments": payload[:split]}}]})
                chunk({"tool_calls": [{"index": index, "function": {"arguments": payload[split:]}}]})
            chunk({}, "tool_calls", (10, 2))
        elif user == "no answer":
            chunk({}, "stop")
        elif user == "broken stream":
            chunk({"role": "assistant", "content": "Partial"})
            return
        else:
            if user in {"hold stream", "force timeout", "open stream then disconnect"}:
                chunk({"role": "assistant", "content": "Waiting."})
                time.sleep(12)
            chunk({"role": "assistant", "content": "Hello "})
            chunk({"content": "from fixture."}, "stop", None if user == "unknown usage" else (5, 3))
        self.event("[DONE]")

    def gemini(self, body):
        contents = body["contents"]
        user = next(part["text"] for item in reversed(contents) if item["role"] == "user"
                    for part in item["parts"] if "text" in part)
        tool_reply = any("functionResponse" in part for part in contents[-1]["parts"])
        self.stream()
        if tool_reply:
            signatures = [part.get("thoughtSignature") for part in contents[-2]["parts"] if "functionCall" in part]
            response_ids = [part["functionResponse"].get("id") for part in contents[-1]["parts"]]
            verified = bool(signatures and all(item == "c2lnLTE=" for item in signatures)
                            and response_ids == [f"tool-{i}" for i in range(len(signatures))])
            parts = [{"text": "Verified answer." if verified else "Tool exchange lost metadata."}]
            usage = (20, 4, 3)
        elif calls := self.requested(user):
            parts = [{"text": "INTERNAL_FIXTURE_THOUGHT", "thought": True}]
            parts += [{"functionCall": {"id": f"tool-{i}", "name": name, "args": args}, "thoughtSignature": "c2lnLTE="}
                      for i, (name, args) in enumerate(calls)]
            usage = (10, 2, 1)
        else:
            parts = [{"text": "Hello from fixture."}]
            usage = (5, 3, 1)
        self.event({"modelVersion": "gemini-3.5-flash-lite", "candidates": [{"index": 0, "finishReason": "STOP",
            "content": {"role": "model", "parts": parts}}], "usageMetadata": dict(zip(
            ("promptTokenCount", "candidatesTokenCount", "thoughtsTokenCount"), usage, strict=True), totalTokenCount=sum(usage))})


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", int(argv[1])), ModelStub).serve_forever()

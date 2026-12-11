"""Loopback provider fixtures for DeepSeek and Gemini wire contracts."""

import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from sys import argv


class ModelStub(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        if self.path == "/api/tags":
            self.json_response({"models": [{"name": "bge-m3:567m", "digest": "fixture-v1"}]})
        else:
            self.send_error(404)

    def json_response(self, body):
        payload = json.dumps(body).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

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
            elif self.path == "/api/embed":
                self.json_response({"model": body["model"], "embeddings": [self.embedding(item) for item in body["input"]]})
            elif self.path.endswith(":embedContent"):
                assert body["outputDimensionality"] == 1024
                assert body["taskType"] in {"RETRIEVAL_QUERY", "RETRIEVAL_DOCUMENT"}
                self.json_response({"embedding": {"values": self.embedding(body["content"]["parts"][0]["text"], 2)}})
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
    def report_selection(user):
        if not user.startswith("{"):
            return None
        try:
            payload = json.loads(user)
        except json.JSONDecodeError:
            return None
        if "facts" not in payload or "allowedSuggestions" not in payload:
            return None
        facts = payload["facts"]
        if "2026-01-12" in facts[0]["text"]:
            time.sleep(9)
        elif "2026-01-19" in facts[0]["text"]:
            time.sleep(2)
        changes = [fact["id"] for fact in facts if fact["id"].startswith("D")][:1]
        summary = "unknown_fact" if "2026-01-05" in facts[0]["text"] else facts[0]["id"]
        return json.dumps({"summaryFactIds": [summary], "changeFactIds": changes,
                           "suggestions": payload["allowedSuggestions"][:1]})

    @staticmethod
    def embedding(text, scale=1):
        if "slow embeddings" in text:
            time.sleep(3)
        if "no matches" in text:
            return [0, 0, scale] + [0] * 1021
        if "admin evidence" in text or text.startswith(("LibSeat 管理员", "LibSeat 运营", "LibSeat administrator", "LibSeat operations")):
            return [0, scale] + [0] * 1022
        return [scale] + [0] * 1023

    @staticmethod
    def requested(text):
        if text.startswith(("tools:", "ops:", "ops-hold:")):
            return json.loads(text.split(":", 1)[1])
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

        def tool_call(name, arguments, call_id):
            chunk({"role": "assistant", "tool_calls": [{"index": 0, "id": call_id, "type": "function",
                "function": {"name": name, "arguments": json.dumps(arguments)}}]})
            chunk({}, "tool_calls", (10, 2))

        proposal = json.loads(user.removeprefix("propose:")) if user.startswith("propose:") else None
        operations = user.startswith(("ops:", "ops-hold:"))
        if user == "upstream failure":
            self.send_error(503)
            return
        if user == "verify ops history" and any('"daily":' in (item.get("content") or "") for item in messages):
            self.send_error(400)
            return
        if operations:
            names = {tool["function"]["name"] for tool in body["tools"]}
            if names != {"getAnalyticsFilters", "queryMetrics", "comparePeriods", "getAnalyticsStatus",
                         "getWaitlistProcess", "queryTrends"}:
                self.send_error(400)
                return
            if messages[-1]["role"] == "tool":
                for item in reversed(messages):
                    if item["role"] != "tool":
                        break
                    reply = json.loads(item["content"])
                    data = reply.get("data", {})
                    if '"daily":' in json.dumps(data) or '"buckets":' in json.dumps(data) or (
                            data.get("kind") == "TREND" and "period" in data):
                        self.send_error(400)
                        return
        self.stream()
        report = self.report_selection(user)
        if report is not None:
            chunk({"role": "assistant", "content": report}, "stop", (18, 5))
        elif proposal is not None:
            args = proposal["query"]
            if messages[-1]["role"] != "tool":
                tool_call("searchAvailableSeats", args, "initial")
            else:
                response = json.loads(messages[-1]["content"])
                if response.get("type") == "searchAvailableSeats":
                    target = response["data"]["items"][0]
                    tool_call("prepareReservation", {"sourceResultId": response["id"], "targetId": target["id"]}, "prepare")
                elif proposal.get("hold"):
                    time.sleep(12)
                    chunk({"content": "Proposal prepared."}, "stop")
                else:
                    chunk({"content": "Proposal prepared."}, "stop")
        elif messages[-1]["role"] == "tool" and operations:
            if user.startswith("ops-hold:"):
                time.sleep(2)
            chunk({"role": "assistant", "content": "MODEL_CLAIM: 999999 imaginary reservations."}, "stop", (20, 4))
        elif messages[-1]["role"] == "tool" and user not in {"exhaust model rounds", "exhaust tool calls"}:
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
        elif user == "remember knowledge":
            chunk({"content": "PRIVATE_FIXTURE_REPLY"}, "stop", (5, 3))
        elif user == "verify knowledge history":
            replayed = any("PRIVATE_FIXTURE_REPLY" in (item.get("content") or "") for item in messages)
            chunk({"content": "Leaked reply." if replayed else "History omitted."}, "stop", (5, 3))
        elif user == "verify ops history":
            chunk({"content": "Operations history compact."}, "stop", (5, 3))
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
        report = self.report_selection(user)
        if report is not None:
            parts = [{"text": report}]
            usage = (18, 5, 0)
        elif tool_reply:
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
    ThreadingHTTPServer((argv[2] if len(argv) > 2 else "127.0.0.1", int(argv[1])), ModelStub).serve_forever()

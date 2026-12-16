#!/usr/bin/env python3
"""Checks what the ai module sends to Anthropic and to OpenAI-compatible servers, against a fake server that
answers like they do (including a tool call and its result). Used by CI: python3 tests/ai/check_ai.py <rbis command...>"""
import json, os, subprocess, sys, tempfile, threading
from http.server import BaseHTTPRequestHandler, HTTPServer

seen = []
failures = []

def check(name, ok, detail=""):
    print(("ok   " if ok else "FAIL ") + name + ("" if ok else f"  ({detail})"))
    if not ok:
        failures.append(name)

class Fake(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        seen.append((self.path, dict(self.headers), body))
        if self.path == "/v1/messages":
            # Anthropic: first a tool call, then text once the tool result arrives
            last = body["messages"][-1]
            if isinstance(last["content"], list) and last["content"][0].get("type") == "tool_result":
                reply = {"id": "msg_2", "type": "message", "role": "assistant", "model": body["model"],
                         "content": [{"type": "text", "text": "Glasgow: 7C, light rain."}], "stop_reason": "end_turn"}
            else:
                reply = {"id": "msg_1", "type": "message", "role": "assistant", "model": body["model"],
                         "content": [{"type": "text", "text": "Checking."},
                                     {"type": "tool_use", "id": "toolu_1", "name": "weather_for", "input": {"city": "Glasgow"}}],
                         "stop_reason": "tool_use"}
        elif self.path == "/v1/chat/completions":
            last = body["messages"][-1]
            if last["role"] == "tool":
                msg = {"role": "assistant", "content": "Glasgow: 7C, light rain."}
                finish = "stop"
            else:
                msg = {"role": "assistant", "content": None, "tool_calls": [
                    {"id": "call_1", "type": "function", "function": {"name": "weather_for", "arguments": "{\"city\": \"Glasgow\"}"}}]}
                finish = "tool_calls"
            reply = {"id": "cmpl", "object": "chat.completion", "choices": [{"index": 0, "message": msg, "finish_reason": finish}]}
        elif self.path == "/bad/v1/messages":
            self.send_response(401)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps({"type": "error", "error": {"type": "authentication_error", "message": "invalid x-api-key"}}).encode())
            return
        else:
            self.send_response(404)
            self.end_headers()
            return
        data = json.dumps(reply).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

server = HTTPServer(("127.0.0.1", 0), Fake)
threading.Thread(target=server.serve_forever, daemon=True).start()
url = f"http://127.0.0.1:{server.server_port}"

script = '''
@tool("Gets the weather for a city.")
fn weather_for(city: String, days: Int = 1) => {city: city, temp_c: 7, days: days}
print(ai.ask("Weather in Glasgow?", tools: [weather_for], system: "Be brief."))
'''
rbis = sys.argv[1:] or ["rbis"]
with tempfile.NamedTemporaryFile("w", suffix=".rbis", delete=False) as f:
    f.write(script)
clean = {k: v for k, v in os.environ.items() if not k.startswith(("ANTHROPIC", "OPENAI", "RBIS_AI"))}
clean["NO_PROXY"] = clean["no_proxy"] = "127.0.0.1,localhost"

def run(extra):
    env = dict(clean, **extra)
    p = subprocess.run(rbis + ["--no-color", f.name], env=env, capture_output=True, text=True, timeout=120)
    return p.returncode, p.stdout.strip(), p.stderr

# --- Anthropic
code, out, err = run({"ANTHROPIC_API_KEY": "sk-test", "RBIS_AI_URL": url})
check("anthropic: the answer comes back", code == 0 and out == "Glasgow: 7C, light rain.", err or out)
a = [s for s in seen if s[0] == "/v1/messages"]
check("anthropic: two requests (ask, then the tool result)", len(a) == 2, len(a))
if len(a) == 2:
    h, b1, b2 = a[0][1], a[0][2], a[1][2]
    check("anthropic: Bearer key and API version headers", h.get("Authorization") == "Bearer sk-test" and h.get("anthropic-version") == "2026-10-21", h)
    check("anthropic: model, max_tokens, system", b1["model"] == "claude-haiku-5-5" and b1["max_tokens"] == 1024 and b1["system"] == "Be brief.", b1)
    check("anthropic: no temperature (removed from the API)", "temperature" not in b1, b1)
    t = b1["tools"][0]
    check("anthropic: tool with name, description and input_schema", t["name"] == "weather_for" and t["description"] == "Gets the weather for a city."
          and t["input_schema"]["properties"]["city"] == {"type": "string"} and t["input_schema"]["required"] == ["city"], t)
    roles = [m["role"] for m in b2["messages"]]
    check("anthropic: user, assistant (tool_use), user (tool_result)", roles == ["user", "assistant", "user"], roles)
    tu = [c for c in b2["messages"][1]["content"] if c["type"] == "tool_use"][0]
    tr = b2["messages"][2]["content"][0]
    check("anthropic: tool_use is sent back as it came", tu == {"type": "tool_use", "id": "toolu_1", "name": "weather_for", "input": {"city": "Glasgow"}}, tu)
    check("anthropic: tool_result carries the tool's answer", tr["type"] == "tool_result" and tr["tool_use_id"] == "toolu_1"
          and json.loads(tr["content"]) == {"city": "Glasgow", "temp_c": 7, "days": 1}, tr)

# --- OpenAI-compatible (as Ollama or LM Studio would be reached)
seen.clear()
code, out, err = run({"RBIS_AI": "openai", "OPENAI_API_KEY": "sk-o", "RBIS_AI_URL": url + "/v1", "RBIS_AI_MODEL": "local-model"})
check("openai: the answer comes back", code == 0 and out == "Glasgow: 7C, light rain.", err or out)
o = [s for s in seen if s[0] == "/v1/chat/completions"]
check("openai: two requests", len(o) == 2, len(o))
if len(o) == 2:
    b1, b2 = o[0][2], o[1][2]
    check("openai: Bearer key", o[0][1].get("Authorization") == "Bearer sk-o", o[0][1])
    check("openai: system message first, model given", b1["messages"][0] == {"role": "system", "content": "Be brief."} and b1["model"] == "local-model", b1)
    fn = b1["tools"][0]
    check("openai: tool as a function with parameters", fn["type"] == "function" and fn["function"]["name"] == "weather_for"
          and fn["function"]["parameters"]["properties"]["days"] == {"type": "integer"}, fn)
    call = b2["messages"][2]
    tool = b2["messages"][3]
    check("openai: assistant tool_calls sent back", call["role"] == "assistant" and call["tool_calls"][0]["id"] == "call_1"
          and json.loads(call["tool_calls"][0]["function"]["arguments"]) == {"city": "Glasgow"}, call)
    check("openai: tool message with tool_call_id", tool["role"] == "tool" and tool["tool_call_id"] == "call_1" and "Glasgow" in tool["content"], tool)

# --- errors read well
code, out, err = run({"ANTHROPIC_API_KEY": "sk-wrong", "RBIS_AI_URL": url + "/bad"})
check("a turned-down key says so", code == 1 and "API key was turned down (401): invalid x-api-key" in err, err)
code, out, err = run({})
check("with nothing set, AI is off and nothing is sent", code == 1 and "AI is off" in err, err)

server.shutdown()
os.unlink(f.name)
sys.exit(1 if failures else 0)

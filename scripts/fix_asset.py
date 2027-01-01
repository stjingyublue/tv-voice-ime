import json, os, urllib.request, urllib.parse

TOKEN = os.environ["GH_TOKEN"]
REPO = os.environ["REPO"]
TAG = "v4.5"
NEW_NAME = "XGIMI-Z4X-VoiceIME-v4.5.apk"
SRC = "https://aka.doubaocdn.com/s/hn9SGvQt4d"
API = "https://api.github.com"


def call(method, url, data=None, ctype="application/json"):
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", "token " + TOKEN)
    req.add_header("Accept", "application/vnd.github+json")
    if data is not None:
        req.add_header("Content-Type", ctype)
    with urllib.request.urlopen(req, timeout=120) as r:
        body = r.read()
        return json.loads(body) if body else None


rel = call("GET", API + "/repos/%s/releases/tags/%s" % (REPO, TAG))
rid = rel["id"]
print("release id", rid, "assets", [(a["name"], a["size"]) for a in rel.get("assets", [])])

for a in rel.get("assets", []):
    call("DELETE", API + "/repos/%s/releases/assets/%d" % (REPO, a["id"]))
    print("deleted", a["name"])

print("downloading apk")
with urllib.request.urlopen(SRC, timeout=300) as r:
    blob = r.read()
print("apk bytes", len(blob))

up_url = "https://uploads.github.com/repos/%s/releases/%d/assets?name=%s" % (
    REPO, rid, urllib.parse.quote(NEW_NAME))
res = call("POST", up_url, data=blob, ctype="application/vnd.android.package-archive")
print("uploaded as", res["name"], res["size"])

body = rel.get("body") or ""
old_line = "文件：极米Z4X语音输入法_V4.5.apk"
new_line = ("文件：XGIMI-Z4X-VoiceIME-v4.5.apk"
            "（GitHub 不支持中文资产名，会剥离中文字符，下载后请重命名为 极米Z4X语音输入法_V4.5.apk）")
if old_line in body:
    body = body.replace(old_line, new_line)
else:
    body = body + "\n\n### 文件名说明\nGitHub 不支持中文资产名，下载后的文件名为 " + NEW_NAME + "，可自行重命名为 极米Z4X语音输入法_V4.5.apk。\n"
call("PATCH", API + "/repos/%s/releases/%d" % (REPO, rid),
     data=json.dumps({"body": body}).encode("utf-8"))
print("notes patched")

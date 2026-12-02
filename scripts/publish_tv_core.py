#!/usr/bin/env python3
"""发布电视版播放核心热更新（单个 liblvguo_core.so，按 CPU 架构各一份）。

  LVGUO_CORE_VERSION=1.1.8.1 CORE_OUT=/tmp/hot scripts/build_core.sh   # 先打热更包
  python3 scripts/publish_tv_core.py /tmp/hot [--notes "说明"]          # 上传到 dl.oneduo.app
  python3 scripts/publish_tv_core.py /tmp/hot --local <目录> --base http://<局域网IP>:<端口>
                                                                       # 只写到本地目录，局域网联调用

R2 布局（与 sync_tv_r2.py 同一个桶）：
  guoduo/tv/core/manifest.json                         清单（绿果核心更新协议，schema 1）
  guoduo/tv/core/v<版本>/<架构>/liblvguo_core.so       核心文件（不可变缓存）

电视端核心启动 2 秒后、以及每次回到首页时读清单；版本比安装包内置的新、ABI 一致、
清单 Ed25519 签名对得上（公钥编进核心）、SHA-256 对得上才下载，下次冷启动生效；
连续两次启动失败自动退回内置核心。
签名内容（每个架构条目一份，放在该条目的 sig 字段）= "version|abiVersion|target|url|sha256|size"，
与核心补丁 0005-core-update-signature.patch 的 manifest_sign_payload 一致。
凭据（不入库）：签名私钥 GUODUO_TV_CORE_KEY 或 ~/.config/oneduo/guoduo_tv_core_ed25519.pem；
ONEDUO_CF_TOKEN 或 ~/.config/oneduo/cf_token；ONEDUO_CF_ACCOUNT 或 ~/.config/oneduo/cf_account。
"""
import argparse
import base64
import datetime
import hashlib
import json
import os
import pathlib
import sys
import urllib.request

PUBLIC = "https://dl.oneduo.app"
PREFIX = "guoduo/tv/core"
ABI_VERSION = 1  # 与核心 config.rs 的 CORE_ABI_VERSION 一致；核心对外接口变了才会变
TARGETS = {"arm64-v8a": "android-arm64-v8a", "armeabi-v7a": "android-armeabi-v7a"}
UA = "GuoDuo-sync/1"


def cf(name, env):
    v = os.environ.get(env)
    f = pathlib.Path.home() / ".config/oneduo" / name
    if not v and f.exists():
        v = f.read_text().strip()
    if not v:
        sys.exit(f"缺少 {env}（或 ~/.config/oneduo/{name}）")
    return v


PUBKEY = "cmJha8kH0WlM/cWl7Tl0Pss/90XTre5zDIp8WuviLE8="  # 与核心里 GUODUO_CORE_SIGN_PUBKEY 一致


def signer():
    from cryptography.hazmat.primitives import serialization
    path = pathlib.Path(os.environ.get("GUODUO_TV_CORE_KEY") or pathlib.Path.home() / ".config/oneduo/guoduo_tv_core_ed25519.pem")
    if not path.is_file():
        sys.exit(f"缺少签名私钥 {path}")
    key = serialization.load_pem_private_key(path.read_bytes(), None)
    pub = base64.b64encode(key.public_key().public_bytes(serialization.Encoding.Raw, serialization.PublicFormat.Raw)).decode()
    if pub != PUBKEY:
        sys.exit("签名私钥和电视端内置公钥不配对，拒绝发布")
    return key


def put(key, data, ctype, cache):
    api = f"https://api.cloudflare.com/client/v4/accounts/{cf('cf_account', 'ONEDUO_CF_ACCOUNT')}/r2/buckets/" \
          f"{os.environ.get('ONEDUO_R2_BUCKET', 'oneduo-dl')}/objects/"
    tok = cf("cf_token", "ONEDUO_CF_TOKEN")
    for i in range(4):
        req = urllib.request.Request(api + key, data=data, method="PUT", headers={
            "Authorization": "Bearer " + tok, "Content-Type": ctype, "Cache-Control": cache, "User-Agent": UA})
        try:
            with urllib.request.urlopen(req, timeout=600) as r:
                if json.loads(r.read()).get("success"):
                    print(f"  ↑ {key}  ({len(data):,} B)")
                    return
        except Exception as e:  # noqa: BLE001
            print(f"  上传失败重试 {i + 1}：{key} {e}")
    sys.exit(f"上传失败：{key}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("hot_dir", help="build_core.sh 用 CORE_OUT 打出的目录（含 version.txt 和各架构子目录）")
    ap.add_argument("--notes", default="")
    ap.add_argument("--local", help="不上传，写到这个本地目录")
    ap.add_argument("--base", help="--local 时清单里文件地址的前缀")
    a = ap.parse_args()

    src = pathlib.Path(a.hot_dir)
    version = (src / "version.txt").read_text().strip()
    if not version:
        sys.exit("version.txt 为空")
    key_ = signer()
    files, artifacts = {}, {}
    base = (a.base or PUBLIC).rstrip("/")
    for abi, target in TARGETS.items():
        so = src / abi / "liblvguo_core.so"
        if not so.is_file():
            sys.exit(f"缺少 {so}")
        data = so.read_bytes()
        if data[:4] != b"\x7fELF":
            sys.exit(f"{so} 不是 ELF 文件")
        key = f"{PREFIX}/v{version}/{abi}/liblvguo_core.so"
        files[key] = data
        art = {"filename": "liblvguo_core.so", "url": f"{base}/{key}",
               "sha256": hashlib.sha256(data).hexdigest(), "size": len(data)}
        payload = f"{version}|{ABI_VERSION}|{target}|{art['url']}|{art['sha256']}|{art['size']}".encode()
        sig = key_.sign(payload)
        key_.public_key().verify(sig, payload)
        art["sig"] = base64.b64encode(sig).decode()
        artifacts[target] = art
    manifest = {"schema": 1, "abiVersion": ABI_VERSION, "version": version, "notes": a.notes,
                "publishedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
                "update": True, "artifacts": artifacts}
    body = json.dumps(manifest, ensure_ascii=False, indent=2).encode()

    if a.local:
        out = pathlib.Path(a.local)
        for key, data in files.items():
            (out / key).parent.mkdir(parents=True, exist_ok=True)
            (out / key).write_bytes(data)
        (out / PREFIX).mkdir(parents=True, exist_ok=True)
        (out / PREFIX / "manifest.json").write_bytes(body)
        print(f"✅ 已写到本地 {out / PREFIX}（版本 {version}）")
        return

    for key, data in files.items():
        put(key, data, "application/octet-stream", "public, max-age=31536000, immutable")
    put(f"{PREFIX}/manifest.json", body, "application/json", "no-cache")
    req = urllib.request.Request(f"{PUBLIC}/{PREFIX}/manifest.json?t={version}", headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=20) as r:
        got = json.loads(r.read())
    if got.get("version") != version:
        sys.exit(f"回读清单版本不对：{got.get('version')}")
    for target, art in artifacts.items():
        with urllib.request.urlopen(urllib.request.Request(art["url"], headers={"User-Agent": UA}), timeout=120) as r:
            if hashlib.sha256(r.read()).hexdigest() != art["sha256"]:
                sys.exit(f"回读 {target} 校验失败")
    print(f"✅ 电视核心 {version} 已发布：{PUBLIC}/{PREFIX}/manifest.json")


if __name__ == "__main__":
    main()

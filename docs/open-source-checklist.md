# 开源发布清单（内部用，开源前按这份清理）

**原则**：开源时不带内部开发历史。从 `main` 导出一份干净的代码，作为公开仓库的**第一个提交**（例如 `GuoDuo TV 1.0.0`）整份提交；之后每次修复照常一条条写清修复内容。内部私有仓库（`81199000/GuoDuo-TV`）保持不动，两边互不影响。

## 1. 要剔除 / 替换的内部信息

| 位置 | 内容 | 处理 |
| --- | --- | --- |
| `scripts/sync_tv_r2.py` | Cloudflare 账号 ID、R2 桶名、本机凭据路径 | 删除整个文件，或改成只读环境变量、无默认值 |
| `scripts/release_tv.sh` | `~/.config/oneduo/...` 签名配置路径 | 改成读环境变量 |
| `docs/tv/latest.json` | 内部发布清单 | 删除 |
| `docs/open-source-checklist.md` | 本文件 | 删除 |
| `src/.../update/UpdateConfig.java` | `MANIFEST` 更新地址 | 保留公开下载地址，或改为空（不检查） |
| `README.md` 发布一节 | 内部发布流程 | 改成通用说明 |
| `AGENTS.md` / `.codebase-memory` 等 | 开发工具文件（如有） | 删除 |
| git 历史 | 所有带版本号的内部提交说明 | 不带历史：`git archive` 出来重新 `git init` |

## 2. 操作步骤（到时候执行）

```bash
# 1) 导出干净代码（只含已提交内容，不含 .git）
mkdir -p /tmp/guoduo-tv-public && git archive main | tar -x -C /tmp/guoduo-tv-public
cd /tmp/guoduo-tv-public
# 2) 按上表删除 / 替换
# 3) 全文扫敏感信息
grep -rnE "89ffdab|oneduo-dl|\.config/oneduo|ghp_|192\.168\." . || echo clean
# 4) 新仓库，单个提交
git init -b main && git add -A && git commit -m "GuoDuo TV 1.0.0"
# 5) 推到公开仓库（新建，不复用私有仓库）
```

## 3. 开源后的提交规范

- 一次修复一个提交，说明写清「修了什么问题 / 改了什么行为」。
- 发版在 Releases 写更新内容；版本号与电视端 `versionName` 一致。

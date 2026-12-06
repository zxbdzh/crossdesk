# 对外 PR 材料（未提交，待 owner 审阅）

## 先说结论

**现在直接提 PR 是重复贡献，不建议。** 官方 #689（base `dev`，作者 CinderDesk，2026-12-06 更新）
已经实现了同一件事，而且比本分支更完整：

| 对比项 | 本分支 | #689 |
| --- | --- | --- |
| 传输方式 | 复用 `clipboard_files` v2 懒传输 | 相同 |
| 兼容标记 | 可选 `"mime": "image/png"` | 相同 |
| 优先级 | 文件 > 文本 > 图片 | 相同 |
| 平台 | 仅 Windows | Windows + macOS + Linux |
| 测试文件 | `windows_clipboard_image_test.cpp` | **同名文件**（内容不同，提交会冲突） |

本分支唯一可能的价值是：Windows 侧的验证用例更细（`CF_DIB` 行序/颜色逐像素断言、
旧行为回归断言、`OleGetClipboard` 回读），以及一个更小的 Windows-only 改动面。

## 三条可选路径（按推荐排序）

1. **评论 #281 / #615，并主动说明可以把 Windows 测试补进 #689**（推荐，风险最低）。
   见 `official-issue.md`。对 #689 作者而言，一个第三方的独立验证是正向贡献。
2. **等 #689 合并后，再针对 `dev` 提补充测试的小 PR**（比如 `CF_DIB` 行序断言）。
   这时不重复功能代码，只补验证，接受度最高。
3. **仍要提功能 PR**：必须先把本分支移植到 `dev` 并解决与 #689 的同名测试文件冲突，
   同时准备好回答「为什么不用 #689」——目前没有强理由，被拒概率高。

## 移植到官方 `dev` 的现状（已实测）

以 `origin/dev`（`3d26873f`）为基准，把本分支 3 个提交的补丁逐文件试打：

```
OK   apps/desktop/src/gui/features/clipboard/clipboard_controller.h
FAIL apps/desktop/src/gui/features/clipboard/clipboard_controller.cpp
OK   apps/desktop/src/gui/features/clipboard/clipboard_file_transfer.h
FAIL apps/desktop/src/gui/features/clipboard/clipboard_file_transfer.cpp
FAIL apps/desktop/src/gui/features/clipboard/clipboard_files_controller.cpp
OK   apps/desktop/src/platform/linux/clipboard.cpp
OK   apps/desktop/src/platform/macos/clipboard.mm
OK   apps/desktop/src/platform/windows/clipboard.cpp
OK   apps/desktop/src/platform/windows/clipboard_file_offer.cpp
OK   apps/desktop/src/tools/clipboard.h
OK   apps/desktop/src/tools/clipboard_file_promise.h
OK   apps/desktop/tests/windows_clipboard_image_test.cpp
OK   apps/desktop/xmake/targets.lua
```

13 个文件里 10 个可直接应用，3 个需要手工适配，原因是 `dev` 上多了按设备同步开关和
`ClipboardFileTransfer::Revoke()` / generation 失效机制：

- `clipboard_controller.cpp`：`dev` 的同步开关与 generation 校验不同，图片状态要跟着新结构放；
- `clipboard_file_transfer.cpp`：需要在 `Revoke()` 新增的失效逻辑旁保留 `mime` 参数；
- `clipboard_files_controller.cpp`：`dev` 仍叫 `SendLocalFiles`，并且每个设备单独判断开关。

**没有在 `dev` 上编译验证过**，只做了 `git apply --check`。真要提 PR，这部分还需要一轮
「移植 + 在 dev 上编过 + 重跑测试」。

## PR 正文草稿（仅路径 3 需要）

标题：`[feat] Windows 端剪贴板图片同步（复用 clipboard_files v2 懒传输）`

> 关联 #281、#615
>
> ### 改动
> - Windows 发送端新增 `Clipboard::HasImage()` / `GetImagePng()`：优先读取 `PNG` / `image/png`，
>   没有时用 WIC 把 `CF_BITMAP` 编码为 PNG（上限 16 MiB、边长 8192）。
> - 图片复用现有 `clipboard_files` v2 懒传输：offer 里新增可选字段 `"mime": "image/png"`，
>   只有「单条 + 该 mime + 大小不超限」才按图片处理。
> - Windows 接收端在 `IDataObject` 中提供 `PNG`、`image/png` 和 32 位自底向上 `CF_DIB`，
>   画图/Office/浏览器可直接粘贴，资源管理器可粘贴为 `Screenshot.png` 文件。
> - 保持文件 > 文本 > 图片的优先级；文本与文件同步行为不变。
>
> ### 兼容性
> 旧版 v2 对端忽略 `"mime"` 字段，仍按普通 PNG 文件粘贴；资源管理器复制的普通 `.png` 不带该字段，
> 不会被误判为截图。
>
> ### 验证
> - `xmake b -y windows_clipboard_image_test` + 运行：通过（Windows 11 26200，MSVC）；
> - `xmake b -y crossdesk`：通过；
> - 覆盖：位图→PNG 编码、mime 协商、按需下载字节一致、`OleGetClipboard` 回读 `PNG`/`CF_DIB`、
>   `CF_DIB` 行序与颜色、普通 PNG 文件和超限 offer 不误判。
> - 未覆盖：双机真实联调、macOS / Linux。
>
> ### 与已有 PR 的关系
> #398 / #525 是 Windows 方案（base `mcp`），#616 是 macOS 草稿（base `mcp`），
> #689 是跨平台懒传输整合（base `dev`，`Fixes #281`）。
> 本 PR 是其中的 Windows-only 最小子集。如果 #689 会被合并，建议只把本 PR 的 Windows 测试作为补充，
> 不再单独引入功能代码。

## 发布前检查清单

- [ ] owner 决定走哪条路径（评论 / 等合并后补测试 / 直接提 PR）
- [ ] 若提 PR：先移植到 `dev` 并编译，处理与 #689 的同名测试文件
- [ ] 若提 PR：确认不包含本 fork 的自用改动（android、更新弹窗等），只保留 Windows 图片剪贴板相关文件
- [ ] 标题、正文、署名规则按 owner 的习惯（中文、Conventional 风格标题）

# 剪贴板图片同步：验证记录与对外材料

任务来源：owner 要求「先自己验证 crossdesk 同步剪贴板不会同步图片，再给官方提 issue」，随后「我们的版本实现一下，然后给官方提 pr」。
本目录保存验证证据和待 owner 审阅的对外草稿，**没有提交任何 issue / PR**。

## 一、问题确认（改代码之前）

Windows 端的同步读取路径只有两条：

- 文件：`Clipboard::GetFiles()` 只读 `CF_HDROP`（资源管理器复制文件时的格式）；
- 文本：`SDL_HASClipboardText()` / `SDL_GetClipboardText()`。

`ClipboardController::HandleLocalUpdate()` 先看文件、再看文本，两者都没有就什么都不发。
截图工具（Win+Shift+S、画图、微信截图等）放进剪贴板的是 `CF_BITMAP` / `CF_DIB` / 注册格式 `PNG`，
不产生 `CF_HDROP`，也没有文本，所以本机复制截图后对端粘贴不出任何内容。

自动化测试里保留了这个回归断言（`apps/desktop/tests/windows_clipboard_image_test.cpp`）：
在剪贴板只有位图时，`Clipboard::GetFiles()` 返回空列表、`Clipboard::GetText()` 返回空串，
与修复前的行为一致。

## 二、本 fork 的实现范围

| 能力 | 状态 |
| --- | --- |
| Windows → Windows 截图/图片双向同步 | 已实现，自动测试通过 |
| 文本、文件剪贴板 | 行为不变（优先级：文件 > 文本 > 图片） |
| 旧版本对端（v2 文件协议） | 兼容，单条 PNG 以普通文件形式可粘贴 |
| macOS / Linux | 未实现：`HasImage()` 返回 false，保持原有行为 |
| 双机真实联调 | 未做（只在本机单进程内完成收发闭环） |

实现要点：

- 复用现有 `clipboard_files` v2 懒传输通道，offer 里新增可选字段 `"mime": "image/png"`；
  只有「单条 + 该 mime + 大小 ≤ 16 MiB」才算图片，避免把普通 PNG 文件当截图处理。
- Windows 发送端优先读取原始 `PNG` / `image/png`，缺失时用 WIC 把 `CF_BITMAP` 编码成 PNG。
- Windows 接收端在 `IDataObject` 中同时提供 `PNG`、`image/png` 与 32 位自底向上 `CF_DIB`，
  画图、Office、浏览器粘贴走 `CF_DIB`，资源管理器粘贴为 `Screenshot.png` 文件。
- 图片落地到独立临时目录，内容哈希去重，并用 `file_offer_` 归属判断避免把收到的图片再发回去。

## 三、验证命令与结果

环境：Windows 11 Pro 10.0.26200，xmake + MSVC，本地构建目录 `build/windows/x64/release`。

```
$ xmake b -y windows_clipboard_image_test
[100%]: build ok, spent 1.781s

$ ./build/windows/x64/release/windows_clipboard_image_test.exe
NOTE: private window station unavailable; using the empty system clipboard
windows_clipboard_image_test passed
EXIT=0

$ xmake b -y crossdesk
[100%]: build ok, spent 163.422s
EXIT=0
```

测试覆盖（均为本机自动化，不是双机联调）：

1. `CF_BITMAP` 剪贴板 → `HasImage()` 为真 → `GetImagePng()` 输出合法 PNG，尺寸与源位图一致；
2. 剪贴板只有位图时，文件/文本通道读不到内容（复现原始缺陷）；
3. 两进程内对端通过 `clipboard_files` v2 交换 offer，`mime=image/png` 被正确识别，按需下载的字节与源 PNG 完全一致；
4. 接收端 `SetFileOffer` 后用 `OleGetClipboard` 取回：`GetData(PNG)` 字节一致，`GetData(CF_DIB)` 为 32bpp、尺寸正确、上下两半颜色正确（验证自底向上行序）；
5. `ClipboardFilePromise::image()` 的边界：普通 PNG 文件不算图片、多条不算、超过 16 MiB 不算。

已知限制：

- 本机环境不允许创建私有窗口站（`CreateWindowStation` 返回 `ERROR_ACCESS_DENIED`，
  沙箱内外都一样），测试在系统剪贴板为空时回退到系统剪贴板，结束后清空；
  若系统剪贴板已有内容则跳过，不会破坏用户剪贴板。
- 未做两台真实设备联调，也未覆盖 macOS / Linux；对外材料里不能声称「双端实测通过」。

## 四、对外材料

- `official-issue.md`：给 #281 的评论草稿（推荐），以及万不得已新建 issue 时的全文草稿。
- `official-pr.md`：PR 标题/正文草稿、与 #398 / #525 / #616 / #689 的关系说明、移植到 `dev` 的现状。

## 五、关键结论

官方已经有一个覆盖同一问题的开放 PR：**#689（base `dev`，跨平台懒传输，作者 CinderDesk）**，
其协议设计与本 fork 的实现高度一致（同样复用 `clipboard_files` v2 + 可选 `"mime": "image/png"`，
同样保持文件 > 文本 > 图片）。因此：

- 直接再提一个 PR 属于重复贡献，维护者大概率会拒；
- 更有价值的路径是先评论 #281 / #615 提供独立复现与验证证据，或把 Windows 侧的自动化测试作为 #689 的补充；
- 如果 owner 仍希望以 PR 形式贡献，本分支的改动可以作为「Windows-only 最小子集」提出，
  但需要先按 `dev` 适配控制器层的按设备开关与 revoke/generation 改动（见 `official-pr.md`）。

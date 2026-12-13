# 子模块本地补丁

这些补丁不进入子模块的历史，只在需要时临时应用。

## svt-av1-github-mirror.patch

minirtc 的 SVT-AV1 包默认只从 GitLab 克隆，当前网络下不稳定。构建前应用：

```bash
git -C deps/submodules/minirtc apply ../../patches/svt-av1-github-mirror.patch
```

应用后子模块会显示 modified；构建完可复原：

```bash
git -C deps/submodules/minirtc checkout -- thirdparty/svt-av1/xmake.lua
```

## nvenc-d3d11-probe.patch

Windows 优先通过 D3D11 探测并使用 NVIDIA 硬件编码。部分驱动在 D3D11 无法打开 NVIDIA 设备时，调用 `cuInit` 会直接崩溃。因此在首次初始化 CUDA 前，先确认能创建 NVIDIA 的 D3D11 设备。此前若已创建设备失败，即使后续 DirectX 恢复，当前进程也会跳过 CUDA 初始化。设备不可用时，让现有逻辑继续尝试系统硬件编码器（例如 Intel Quick Sync），H.264 还可回退到软件编码。此检查同样覆盖 CUDA 解码初始化。

补丁中的 `tests/nvenc_d3d11_probe_test.cpp` 在独立进程中记录 `cuInit` 调用次数。可用的 NVIDIA 设备直接探测 H.264 和 H.265，无法创建设备时验证跳过 CUDA，两种场景均应为零次。

release-fork 流程在构建前自动应用该补丁；本地构建同样需要手动应用：

```bash
git -C deps/submodules/minirtc apply ../../patches/nvenc-d3d11-probe.patch
```

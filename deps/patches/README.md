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

Windows 上 H.265 能力探测会临时创建并销毁 CUDA 上下文，释放时曾在部分 NVIDIA 驱动上触发访问冲突，导致被控进程退出。补丁让探测优先走与实际编码一致的 D3D11 路径，DirectX 不可用时再回退 CUDA。

release-fork 流程在构建前自动应用该补丁；本地构建同样需要手动应用：

```bash
git -C deps/submodules/minirtc apply ../../patches/nvenc-d3d11-probe.patch
```

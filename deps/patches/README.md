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

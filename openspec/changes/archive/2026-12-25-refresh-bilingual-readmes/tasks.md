## 1. 双语首页改版

- [x] 1.1 重写 README.md，按 v0.6.1 标签与主分支差异核对功能，保留截图、升级提示、隐私边界和开发入口。
- [x] 1.2 同步 README.zh-CN.md，逐节核对示例、限制、配置、模块与链接。

## 2. 验证

- [x] 2.1 检查两份完整差异、文末语言、链接与图片路径，运行 git diff --check 和 static-config.test.mjs。
- [x] 2.2 运行 openspec validate refresh-bilingual-readmes --strict，确认未改变行为契约。

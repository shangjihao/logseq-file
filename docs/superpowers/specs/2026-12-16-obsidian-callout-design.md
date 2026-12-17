# Obsidian Callout 语法原生渲染支持设计

## 意图与背景

Logseq 当前仅支持 `#+BEGIN_PINNED` / `#+BEGIN_NOTE` 等非标准语法渲染提示块（`.admonitionblock`）。为了贴近原生 Markdown 语法、提升笔记在不同工具（Obsidian、GitHub 等）间的可移植性，直接在 Logseq 前端渲染层原生兼容 Obsidian Callout 语法，并保持与现有 `#+` 提示块一致的视觉效果。

## 目标、非目标与反目标

**目标**
- 识别 Markdown 引用块（`> ...`）中的 Obsidian Callout 语法：
  - 基础提示块：`> [!note]`
  - 自定义标题：`> [!note] 关于 Agent Loop 的思考`（标题支持行内 Markdown，如粗体、双链等）
  - 默认折叠：`> [!tip]- 点击展开详情`
  - 默认展开且可折叠：`> [!tip]+ 实现原理`
- 保留 Logseq 原生 6 种类型（`note / tip / important / caution / warning / pinned`）的图标与样式不变，同时为 Obsidian 官方支持的其余 Callout 类型分别添加独立的图标与配色（仍沿用 `.admonitionblock` 布局）；未知类型按 Obsidian 惯例兜底为 `note`。
- 渲染外观与原生 `#+BEGIN_*` 保持一致，自动适配 Logseq 主题。
- 折叠状态为视图层临时状态，点击标题切换折叠时**不触发进入块编辑**、**不修改 `.md` 源文件**。
- 正文完整保留 Logseq 原生块级/行内渲染能力（双链、块引用、列表、代码块、LaTeX、嵌套 Callout 等）。

**非目标**
- 不修改 `mldoc` 底层解析器或 `.md` 存储格式。
- 不持久化折叠状态到文件或数据库。
- 暂不改动独立 HTML/OPML/Text 导出器（`src/main/frontend/handler/export/*.cljs`）。

**反目标**
- 普通 Markdown 引用块（不以 `[!type]` 开头）行为或样式发生任何回归。
- 点击折叠标题时误触发 Logseq 进入块编辑模式，或点击正文时无法正常编辑块。
- 破坏现有 `#+BEGIN_*` 语法的渲染或编辑器补全行为。

## 约束

- 仅修改前端渲染层及相关样式与测试，保持纯函数解析逻辑与 UI 组件解耦，便于单元测试。
- 不引入新的第三方依赖。

## 实现方案

直接在 Logseq 前端渲染层原生支持 Obsidian Callout 语法：在 `block.cljs` 的 `["Quote" l]` 渲染分支识别 Callout AST，复用并扩展 `ui/admonition` 渲染图标、标题与折叠交互，原生 Rum/React 渲染且不修改 `.md` 源文件。

## 设计细节

### 1. Callout AST 解析（纯函数模块）
新增纯函数解析模块（如 `src/main/frontend/format/callout.cljs`），输入 `["Quote" l]` 中的块级 AST 列表 `l`：
- 仅当首元素为 `["Paragraph" inlines]` 时尝试匹配 Callout 头部。
- 提取首行（首个 `["Break_Line"]` / `["Hard_Break_Line"]` 之前，或整个段落）的起始文本，匹配正则（大小写不敏感）：
  `^\[!([a-zA-Z0-9_-]+)\]([+-])?(?:[ \t]+(.*))?$`
  - 不匹配时返回 `nil`，`block.cljs` 走原有 `:blockquote` 渲染。
- 匹配成功时返回：
  - `:raw-type`：原始类型名（如 `"info"`、`"tip"`）
  - `:admonition-type`：规范化后的类型名（Logseq 原生 6 种 + Obsidian 新增 10 种，别名归一到对应主类型，未知类型兜底为 `"note"`）
  - `:foldable`：`:collapsed`（`-`）、`:expanded`（`+`）或 `nil`（不可折叠）
  - `:title-inlines`：剥离 `[!type][+/-]` 及紧随空白后的首行剩余 inline AST 列表（保留行内格式；为空时为 `nil`）
  - `:body-blocks`：首段换行后的剩余 inline 组成的 `["Paragraph" ...]`（若非空）拼接 `(rest l)`。

### 2. 支持的类型与图标（保留现有 + 补齐 Obsidian 全部类型）
所有类型大小写不敏感，统一复用 `.admonitionblock` 布局：
- **Logseq 原生 6 种（图标与样式维持现状）**：
  - `note`
  - `tip`（Obsidian 别名：`hint`）
  - `important`
  - `caution`
  - `warning`（Obsidian 别名：`attention`）
  - `pinned`
- **新增 Obsidian 官方类型（各自独立 SVG 图标与语义配色，定义于 `svg.cljs`）**：
  - `abstract`（别名：`summary`, `tldr`）
  - `info`
  - `todo`
  - `success`（别名：`check`, `done`）
  - `question`（别名：`help`, `faq`）
  - `failure`（别名：`fail`, `missing`）
  - `danger`（别名：`error`）
  - `bug`
  - `example`
  - `quote`（别名：`cite`）
- **未知类型**：`[!xxx]` 未命中上述列表时，按 Obsidian 惯例兜底使用 `note` 图标与样式，标题保留自定义文本或原始类型名。

### 3. UI 渲染与交互（我的默认建议，供确认）
在 `src/main/frontend/ui.cljs` 扩展 `admonition`（或新增内部状态组件 `callout-admonition`，保持原 2 参数 `ui/admonition` 调用 100% 向后兼容）：
- **无自定义标题且不可折叠**（`> [!note]`）：与原生 `ui/admonition` 渲染完全一致，不额外显示标题栏。
- **有自定义标题或可折叠**：
  - 沿用 `.flex.flex-row.admonitionblock.align-items.{type}` 外框和左侧 `.admonition-icon`。
  - 右侧内容区顶部增加标题栏（粗体）；若可折叠但未写自定义标题，默认标题为首字母大写的 `:raw-type`（如 `Tip`、`Info`）。
  - 可折叠时在标题栏显示折叠箭头（复用 `ui/rotating-arrow`），`-` 初始折叠、`+` 初始展开。
  - 点击标题栏在 `on-mouse-down` / `on-click` 阻止冒泡（`util/stop`）并切换本地 Rum atom 状态，避免触发 Logseq 进入块编辑；点击正文区域正常冒泡以进入编辑。
  - 当仅含标题无正文时（如单行 `> [!note] 仅标题`），正常显示标题且不渲染空正文区。

### 4. 接入点与样式
- `src/main/frontend/components/svg.cljs`：保留现有 6 个 admonition 图标不变，新增 Obsidian 10 个类型的 SVG 图标组件。
- `src/main/frontend/ui.cljs`：扩展 `admonition` 的图标分派表，并支持可选标题与折叠交互。
- `src/main/frontend/components/block.cljs`：在 `markup-element-cp` 的 `["Quote" l]` 分支先调用 Callout 解析器，命中则渲染 Callout Admonition，未命中则保持原 `:blockquote`。
- `src/main/frontend/common.css`：仅补充 Callout 标题栏与折叠箭头的最小必要样式，复用 `.admonitionblock` 现有主题样式。

## 留给实现阶段确认的细节

- 确认 `mldoc` 对 `> [!note] 标题` 中 `[!note]` 的实际 inline AST 切分形式（单 `Plain` 节点或跨多节点），并在单元测试中覆盖多段落、行内格式标题、嵌套 Callout、纯单行标题及普通引用块回归用例。
- 验证当前仓库的 ClojureScript 单测运行方式并补齐对应测试。

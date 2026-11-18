# 儿童端「答题闯关首页 + 排行榜」UI 设计规范

> 适用项目：`/Users/yxy/Projects/tvlock` · PhoneGuard（Java 手写 UI，无 XML、无图片资源、无自定义字体）
> 基础 token 来源：`.../guard/Ui.java`（v2.9.54 对比度修偏后的版本）
> 目标：儿童端活泼、大方、有成就感；与冷静蓝灰的家长端「同源但不同气质」

---

## 0. 设计前提与总原则

1. **只用三样东西**：代码画的形状（`GradientDrawable` / `ShapeDrawable` / `View` 背景）、颜色、系统 emoji（`TextView` 直接 `setText("🚀")`）。禁止引入任何 png/webp/drawable 图片、禁止 `Typeface.createFromAsset`、禁止自定义字体，只用 `Typeface.DEFAULT_BOLD` / `DEFAULT`。
2. **复用现有 token**：儿童端不另起炉灶，颜色/圆角/按钮全部走 `Ui.java` 的常量与工厂方法（`Ui.primary` / `Ui.ghost` / `Ui.card` / `Ui.chip` / `Ui.round` …）。新增颜色统一放进新建的 `UiKids.java`（见 §5.1），避免污染家长端。
3. **视口约定**：手机竖屏，内容放在 `ScrollView` + 竖直 `LinearLayout` 里（与 `TabBar.select()` 里的 `page` 一致，padding 16dp）。所有尺寸用 `Ui.dp(ctx, x)`。
4. **一屏一焦点**：闯关首页第一屏只让孩子看到「我的小人 + 大开始按钮 + 学习进度」，排行榜/设置往下放，避免选择过载。
5. **成就感动效**：只用 `ViewPropertyAnimator`（`animate().scaleX().alpha()`）做轻微反馈，尊重系统「减少动画」设置（见 §6.4）。

---

## 1. 闯关首页（孩子进来第一眼看到什么）

### 1.1 页面结构（自上而下的 LinearLayout 树）

```
ScrollView (BG=#EAF3FF, fillViewport=true)
└── page: LinearLayout (VERTICAL, padding=16dp)
    ├── ① 顶部欢迎行：Horizontal LinearLayout
    │    ├── avatarView (TextView, emoji, 56dp 圆形蓝底)   ← 未设名字时显示 "🦊" 默认 + 引导角标
    │    └── 文案 LinearLayout (VERTICAL)
    │         ├── hello: TextView  "嗨，小探险家！" / 已设名字 "嗨，朵朵！👋"
    │         └── sub:   TextView  "今天也要加油闯关哦～" (SUB 次文字)
    │
    ├── ② 引导条 guideBar (仅未设置名字/头像/年级时显示，黄底胶囊)  ← 见 1.3
    │    └── "⭐ 先给自己起个名字、挑个头像吧 →"  点击 → 打开「我的设置卡」
    │
    ├── ③ 学习进度卡 progressCard (Ui.card 白色圆角卡)
    │    ├── header: Ui.header(ctx, "我的学习进度")
    │    ├── 一行三个数据格 (Horizontal, weight=1 each)
    │    │    ├── 闯关数  大数字 + "关"     例 12 关
    │    │    ├── 正确率  大数字 + "%"      例 86%
    │    │    └── 连续天数 大数字 + "天"     例 3 天
    │    ├── 进度条 track (圆角灰底) + fill (蓝→绿渐变)   "距离下一关还差 8 题"
    │    └── 一行小字 "再答 8 题就能解锁 🚀 太空关！"
    │
    ├── ④ 科目选择区 (Ui.header "选一个科目开始闯关")
    │    └── 科目卡片网格 (GridLayout 2列 或 两个一行 Horizontal weight=1)
    │        每卡: emoji(🔢/📖/🔤) + 科目名 + "已闯 N 关" 小字
    │        选中态: 蓝描边 + 浅蓝底；点击 → 进入 §2 关卡选择页
    │
    ├── ⑤ 主按钮 startBtn = Ui.primary(ctx, "🚀 开始闯关", l)  ← 全页最大、最醒目
    │    (点击 → 用当前选中科目进入关卡页；无选中默认数学)
    │
    └── ⑥ 入口行 (Horizontal, 两个 ghost 按钮 weight=1)
         ├── "🏆 排行榜"  → §3
         └── "⚙ 我的设置" → 设置卡（名字/头像/年级，见 1.3）
```

### 1.2 关键控件说明

- **① 欢迎行头像**：`Ui.round(UiKids.BLUE_SOFT, 28, ctx)` 做圆形底（半径 = 28dp，view 尺寸 56dp），上面居中放一个 emoji `TextView`（textSize 30sp）。未设置时 `avatarEmoji="🦊"`，点击直接进设置。
- **③ 数据格数字**：`textSize 28sp`、`Typeface.DEFAULT_BOLD`、颜色 `Ui.PRIMARY`；单位小字 `14sp` `Ui.SUB`。三个格子间用 1dp 的 `SOFT_LINE` 竖线分隔（代码画：`View v = new View(ctx); v.setBackgroundColor(Ui.SOFT_LINE);`，宽 `Ui.dp(ctx,1)`，高 `match_parent`，左右 margin 12dp）。
- **③ 进度条**：外层 `track` 高 12dp、`Ui.round(UiKids.TRACK_GRAY, 6, ctx)`；内层 `fill` 用 `GradientDrawable(LEFT_RIGHT, {PRIMARY, GREEN})` 圆角 6dp，宽度按百分比动态算 `lp.width = Ui.dp(ctx, (int)(trackWidthDp * pct))`。注意 fill 要放到一个固定宽度的 `FrameLayout` 里才能按比例。
- **④ 科目卡片**：自定义一个 `LinearLayout`，背景 `Ui.roundStroke(isSel ? Ui.PRIMARY : Ui.CARD, isSel ? Ui.PRIMARY : Ui.SOFT_LINE, isSel?2:1, UiKids.R_CARD, ctx)`；emoji 28sp + 名称 18sp bold + 进度 12sp SUB。三科数据来自现有 `QuestionBank`：数学🔢 / 语文📖 / 英语🔤，与 `MainActivity.SUBJECTS` 顺序一致。
- **⑤ 主按钮**：直接 `Ui.primary(...)`，因为项目里它已经是「实心蓝 + 白字 5.82:1 + 52dp 高 + 18dp 圆角」，儿童端沿用即可，无需改。

### 1.3 首次引导设置名字/头像的体验（不打断、可跳过）

**原则**：孩子一进来不弹模态框（不打断探索感），而是用**顶部引导条 + 头像点击**软引导。

- 判定条件：`Prefs.getKidName(ctx).isEmpty() || Prefs.getKidAvatar(ctx).isEmpty() || Prefs.getGrade(ctx)<0`（建议新建 `KidPrefs.java`，用 `SharedPreferences` 存，key 见 §5.4）。
- 未设置时：显示 §1.1 的 ② 引导条（黄底 `UiKids.YELLOW_SOFT`，深墨字 6.4:1），文案「⭐ 先取个响亮的名字，挑个喜欢的头像吧 →」，点击 → 打开「我的设置卡」。
- 点击头像 / 「我的设置」按钮 → 弹出**底部设置卡**（用 `AlertDialog` + 自定义 `View`，或项目里已有的 `BottomSheet` 方式；无则 `Dialog` 自定义）：
  - 名字：`Ui.edit(ctx, "给自己起个名字", KidPrefs.getName(ctx), 0)`（复用现有输入框）。
  - 头像：emoji 九宫格（见 §4），点选高亮。
  - 年级：6 个胶囊 `Ui.chip`（一年级…六年级，与 `MainActivity.GRADES` 一致），单选。
  - 底部「保存，出发！」= `Ui.primary(...)`；允许名字留空自动用「小探险家」。
- 保存后：引导条消失，欢迎行换成真实名字 + 头像，`Toast.makeText(ctx,"设置好啦，开始闯关吧！",Toast.LENGTH_SHORT).show()`。

---

## 2. 关卡选择 / 闯关进行页

### 2.1 关卡选择页（点科目卡片后进入）

```
ScrollView(BG) → page(V, padding16)
├── 顶栏: Horizontal
│    ├── backBtn TextView "‹ 返回" (24sp, PRIMARY_DK)  → finish()
│    └── title "🔢 数学 · 一年级" (20sp bold, INK, weight=1, 居中)
├── 进度横幅: Ui.card → "已解锁 6 / 12 关 · ⭐ 累计 18 颗星"
├── 关卡网格 GridLayout (4列) —— 每格是一个「关卡按钮」：
│    ├─ 已通关: 圆形绿底 #4FD1A0, 中间 "✓", 下方 "第1关"
│    ├─ 当前关: 圆形黄底 #FFD66B + 呼吸动画, 中间 "🚀", 下方 "第7关", 描边 PRIMARY 2dp
│    ├─ 未解锁: 圆形灰底 #E3EAF5, 中间 "🔒", 下方 "第8关"
│    └─ 每关下方 1~3 颗小星 emoji "⭐"(已得) / "☆"(未得, 用空心星形代码画或 "☆" 字符)
└── 底部: Ui.ghost "🏆 看看我在第几名 →"  → §3
```

- **关卡按钮尺寸**：圆形 view 56dp × 56dp；用 `Ui.round(fill, 28, ctx)` 做圆底，居中 `TextView` 放 emoji/✓（22sp）。网格用 `GridLayout` 或「4 个 Horizontal 行，每行 4 个 weight=1 子 view」，间距 12dp。
- **呼吸动画**（仅当前关）：`current.animate().scaleX(1.08f).scaleY(1.08f).setDuration(700).withEndAction(...).start()` 循环；检测 `Settings.Global.getFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)==0` 则关掉（见 §6.4）。
- 关卡数据：每关题量建议 5 题（与 `GuardState` 一轮答题量对齐），答对 ≥4 得 3 星、≥3 得 2 星、其余 1 星。

### 2.2 闯关进行页

> 复用现有 `QuizActivity` 的答题内核（出题/判对错/放行逻辑），仅在**外壳加闯关皮肤**：进度改为「第 3 / 5 题」+ 关卡星条，答对反馈更夸张。不改变现有防绕过、防小窗逻辑。

```
全屏 LinearLayout(VERTICAL, 背景 Ui.sky(ctx) 天空渐变)
├── 顶栏: "← 退出" | "🚀 第7关" (居中) | "3/5"
├── 题目进度条: 5 个小圆点，答过变绿/错变红，当前放大
├── 题干卡: Ui.card → TextView 22sp bold INK  "7 + 8 = ?"
├── 选项区: 4 个 Ui.option(ctx, text, l) 纵向，间距 12dp
│    (答对: 背景改绿 #4FD1A0 + 右侧 "✓"; 答错: 红 #FF8F9C + 抖动动画)
├── 成就反馈层 (答对瞬间, FrameLayout 覆盖): 大 "🎉 太棒了！+⭐" 弹出放大淡出
└── 底部: "家长免答题" 文字链(保留, 11sp SUB) —— 复用现有 PinGate 逻辑
```

- 所有出题/判题/计数 API 直接调用现有 `QuestionBank`（`grade`、`subject` 字段）、`QuizActivity` 的提交逻辑，不重写。
- 答对反馈动画：`view.animate().scaleX(1.3f).scaleY(1.3f).alpha(0f).setDuration(600).start()`， honors reduced-motion。

---

## 3. 排行榜页（两个 tab / 筛选 / 我的排名 / 列表）

### 3.1 页面结构

```
ScrollView(BG) → page(V, padding16)
├── 大标题: "🏆 排行榜" (24sp bold, INK, 居中)
├── Tab 行: Horizontal, 两个 weight=1 的 tabButton (自定义圆角胶囊, 见下)
│    ├── tab1 "🚀 闯关数"   (选中)
│    └── tab2 "🎯 正确率"   (未选)
├── 筛选行: Horizontal, gap 8dp
│    ├── gradeChip  "三年级 ▾"  (Ui.chip, 点击弹年级选择)
│    └── subjectChip "数学 ▾"   (Ui.chip, 点击弹科目选择)
│    (默认取「我的」年级科目；榜按年级+科目分榜)
├── 我的排名卡 myRankCard  ← 置顶、醒目，见 3.2
├── 榜单列表 listBox: 竖直 LinearLayout, 每行见 3.3
│    (只显示第1~3名 + 我前后各1名；中间用 "⋯" 省略行，仿微信步数)
└── 底部说明: note "榜单每小时更新 · 和同年级小朋友一起比"
```

### 3.2 Tab 按钮（不用系统 TabLayout，纯代码）

- 两个 `Button`，选中态背景 `Ui.round(Ui.PRIMARY, UiKids.R_PILL, ctx)` + 白字 bold；未选 `Ui.round(UiKids.SOFT_GRAY, UiKids.R_PILL, ctx)` + `INK` 字。高度 40dp，圆角 20dp。点击切换重绘 listBox。
- 正确率榜：排序字段 = `correct/answered`（`correct` 为 0 时不参与排名或排末尾），显示 `xx%`；闯关数榜：排序字段 = `levelsPassed`。

### 3.3 我的排名卡（置顶、像微信步数那样「我在第几名」）

```
myRankCard = LinearLayout(HORIZONTAL, 背景 Ui.roundStroke(UiKids.YELLOW_SOFT, Ui.YELLOW, 2, UiKids.R_CARD, ctx), padding 14dp)
├── 奖牌 emoji: "🥇"/"🥈"/"🥉"/"🏅" (32sp)  —— 按名次选
├── 文案 V:
│    ├── "我排第 3 名" (20sp bold, INK)
│    └── "超过了同年级 87% 的小朋友 🎉" (13sp, SUB)
└── 右侧大数字: "128" (28sp bold, PRIMARY) + 单位 "关"/"%" (12sp)
```

- 名字高亮：我的行在榜单里也标黄底（`UiKids.YELLOW_SOFT`）并加「我」小胶囊（黄底深墨字 6.4:1）。

### 3.4 榜单列表行样式（每行 60dp）

```
row = LinearLayout(HORIZONTAL, gravity=center_vertical, padding 12dp)
├── rankNo: TextView  "1"/"2"/"3" (16sp bold, 前三名颜色 #C8860B 金/灰/铜, 其余 SUB), 宽 36dp
├── avatar: TextView emoji (28sp, 圆形底 UiKids.BLUE_SOFT 40dp)
├── name:   TextView "小明" (16sp, INK, weight=1)
├── [我的行] "我" 小胶囊
├── value:  TextView "128 关" / "96%" (16sp bold, PRIMARY)
└── 分隔线: 1dp SOFT_LINE (最后一行不加)
```

- 前三名名字前加 emoji：🥇🥈🥉（直接拼到 name 文本前）。
- 数据为空/未登录：显示空状态 `note("还没有榜单数据，快去闯关上榜吧！🚀")`。

---

## 4. 头像方案（emoji，无图片）

### 4.1 为什么用 emoji + 代码圆底

- emoji 是系统字形，不算「图片资源」，也不涉及自定义字体；各 Android 版本都渲染。
- 统一放 `Ui.round(UiKids.BLUE_SOFT, 28, ctx)` 圆形底上（56dp），emoji 居中 30sp，视觉统一、无图片依赖。

### 4.2 推荐头像集合（适配儿童、积极可爱）

```
动物组: 🦊 🐼 🐯 🐨 🐰 🦁 🐻 🐸 🐧 🦄
职业/梦想: 🚀 👨‍🚀 👩‍🚀 🎨 🎵 ⚽ 🏀 🧑‍🎓 🔬 🏰
自然/萌物: 🌈 ⭐ 🌻 🍀 🐳 🦋 🌙 ☀️ 🍄 🐙
```

- 设置页九宫格默认展示第一组前 9 个（🦊🐼🐯🐨🐰🦁🐻🐸🐧），可左右切换组。
- 选中态：该 emoji 的圆形底改 `Ui.roundStroke(Ui.PRIMARY, Ui.PRIMARY, 2, 28, ctx)`，并加轻微放大动画。
- 存储：只存 emoji 字符串到 `SharedPreferences`（key `kids_avatar`），不存图。

---

## 5. 可直接用的 token（颜色/字号/间距/圆角 + Java 常量）

### 5.1 现有 token（直接 import `Ui.java`，不要改）

| 语义 | 常量 | 色值 | 用途 |
|---|---|---|---|
| 背景 | `Ui.BG` | `#EAF3FF` | 页面底 |
| 卡片 | `Ui.CARD` | `#FFFFFF` | 卡片底 |
| 主文字 | `Ui.INK` | `#3A4A66` | 标题、正文 |
| 次文字 | `Ui.SUB` | `#667795` | 说明（白底 4.53:1 ✅） |
| 主色 | `Ui.PRIMARY` | `#2563BE` | 主按钮/强调（白字 5.82:1 ✅） |
| 深主色 | `Ui.PRIMARY_DK` | `#1E4F9C` | 按下/深蓝字 |
| 浅蓝底 | `Ui.SOFT` | `#E8F1FF` | 未选中胶囊 |
| 描边 | `Ui.SOFT_LINE` | `#D9E6FB` | 卡片/输入框描边 |
| 柔绿 | `Ui.GREEN` | `#4FD1A0` | 通关/答对底 |
| 柔红 | `Ui.RED` | `#FF8F9C` | 答错底 |
| 黄 | `Ui.YELLOW` | `#FFD66B` | 星星/高亮 |
| 橙 | `Ui.ORANGE` | `#FFB15C` | 点缀 |
| 成功字 | `Ui.GOOD_TXT` | `#1F7A5C` | 状态成功 |
| 警示字 | `Ui.BAD_TXT` | `#B3323F` | 状态警示 |
| 默认圆角 | `Ui.R` | `18` dp | 卡片圆角 |

### 5.2 儿童端新增 token（新建 `UiKids.java`，仅儿童页引用）

```java
package com.gathin.tvlock.guard;

/** 儿童端专属 token：在 Ui 基础上补活泼色与圆角，家长端不引用本类。 */
public final class UiKids {
    // —— 圆角 ——
    public static final int R_CARD = 20;   // 儿童卡片更圆润
    public static final int R_PILL = 20;   // 胶囊/圆头像半径=高的一半
    public static final int R_BUBBLE = 14; // 小气泡

    // —— 新增颜色（对比度见 §5.5）——
    public static final int YELLOW_SOFT = 0xFFFFF3CC; // 我的排名浅黄底（深墨字 8.06:1）
    public static final int BLUE_SOFT   = 0xFFE8F1FF; // 头像圆底（同 Ui.SOFT）
    public static final int SOFT_GRAY   = 0xFFE3EAF5; // 未解锁/未选中底色
    public static final int TRACK_GRAY  = 0xFFD7E2F2; // 进度条轨道
    public static final int GOLD_TEXT   = 0xFFC8860B; // 第1名数字（金，深底上用）
    public static final int SILVER_TEXT = 0xFF7A8699; // 第2名
    public static final int BRONZE_TEXT = 0xFFB26A3E; // 第3名

    private UiKids() {}
}
```

- 颜色写法沿用项目习惯 `Color.parseColor("#FFF3CC")` 也可以；用 `0xFFAARRGGBB` 整数字面量更省，二者等价。

### 5.3 字号（sp，全部系统默认字体）

| 用途 | 大小 | 字重 |
|---|---|---|
| 页面大标题 | 24 | DEFAULT_BOLD |
| 欢迎语 / 排行榜标题 | 22–24 | DEFAULT_BOLD |
| 卡片小标题 (`Ui.header`) | 15 | DEFAULT_BOLD |
| 科目名 / 关卡名 | 18 | DEFAULT_BOLD |
| 数据大数字 | 28 | DEFAULT_BOLD |
| 正文 / 选项 (`Ui.option`) | 20 | 普通/bold |
| 主按钮 (`Ui.primary`) | 16 | DEFAULT_BOLD |
| 胶囊 (`Ui.chip`) | 14 | 普通 |
| 说明文字 (`Ui.note`) | 13 | 普通 |
| 底栏小字 | 11 | 普通 |

### 5.4 间距 / 尺寸（dp，全部 `Ui.dp(ctx, x)`）

- 页面 padding：**16**；卡片内 padding：**16 横 / 14 纵**（`Ui.card` 已内置）。
- 元素间距：标题与内容 **8**；卡片之间 **14**（`Ui.card` 自带 bottomMargin）；按钮顶部 **10**（`Ui.primary` 自带）。
- 控件高度：主按钮 **52**；次按钮/chip **42–48**；榜单行 **60**；进度条 **12**；头像圆 **56**。
- 触摸目标：所有可点区域 ≥ **48dp**（WCAG 2.5.5 / 儿童误触防护）。

### 5.5 对比度核对（WCAG 公式实测，AA 门槛：正文 4.5:1 / 大字与图形 3:1）

| 组合 | 比值 | 结论 |
|---|---|---|
| 白字 on `Ui.PRIMARY #2563BE` | **5.82:1** | ✅ 正文 AA |
| `Ui.SUB #667795` on 白 | **4.53:1** | ✅ 正文 AA |
| `Ui.INK #3A4A66` on 白 | **8.93:1** | ✅ |
| `Ui.INK` on `Ui.BG #EAF3FF` | **7.98:1** | ✅ |
| `Ui.SUB` on `Ui.BG` | **4.05:1** | ⚠️ 仅用于≥18sp或非关键说明，关键说明放白卡上 |
| `Ui.INK` on `Ui.YELLOW #FFD66B` | **6.41:1** | ✅ 星星/我的排名深字 |
| `Ui.INK` on `UiKids.YELLOW_SOFT #FFF3CC` | **8.06:1** | ✅ 我的排名卡 |
| 白字 on `UiKids.SOFT_GRAY` | — | ❌ 禁用；未选中态一律用深字 `INK/PRIMARY_DK` |
| 白字 on `Ui.ORANGE #FFB15C` | **1.80:1** | ❌ 严禁；橙底上只放 `INK`（4.97:1） |

> 关键结论：**儿童端"活泼"靠底色+emoji+圆角实现，不靠白字压浅色**。所有橙/黄/绿浅底上的文字一律用 `Ui.INK` 深墨色，不用白字。

### 5.6 存储（`KidPrefs.java`，用现有 SharedPreferences 模式）

```java
// 文件 kids_prefs，MODE_PRIVATE
KEY_NAME   = "kids_name";    // String，默认 ""
KEY_AVATAR = "kids_avatar";  // String，emoji，默认 "🦊"
KEY_GRADE  = "kids_grade";   // int，0..5 对应一年级..六年级，-1 未设
```

---

## 6. 儿童端 vs 家长端视觉区分

### 6.1 同源不同气质（不换色板，换"密度与情绪"）

| 维度 | 家长端（现状，冷静蓝灰） | 儿童端（新页面，活泼大方） |
|---|---|---|
| 底色 | `Ui.BG #EAF3FF` 纯色 | 同色，但页面顶部叠加 `Ui.sky()` 天空渐变 / 更多留白 |
| 卡片圆角 | `Ui.R=18` | `UiKids.R_CARD=20`，更圆润 |
| emoji | 几乎不用（图标用 `▤⚙▣⚕` 几何符） | 大量用（头像/科目/关卡/奖励/名次） |
| 色彩饱和度 | 克制，蓝+灰为主 | 黄/绿/橙点缀更频繁（星星、通关绿、奖励黄） |
| 字号 | 13/15/16 偏小、信息密 | 标题 24、数字 28、选项 20，字大行疏 |
| 动效 | 基本无 | 呼吸/弹跳/星星飞入（轻微、可关） |
| 文案语气 | 「设备状态」「免打扰时段」 | 「嗨，朵朵！」「太棒了！+⭐」 |
| 反馈 | Toast 简短 | 夸张成就层 + emoji 鼓劲 |
| 引导 | 直接表单 | 软引导条 + 可跳过的设置卡 |

### 6.2 结构上的隔离（避免互相污染）

- **代码**：儿童页全部新建 `KidsHomeActivity` / `KidsLevelActivity` / `KidsRankActivity`（或作为现有 `QuizActivity` 的皮肤分支），只 `import Ui` + 新建的 `UiKids`；**不修改** `Ui.java` 任何常量，家长端视觉零回归。
- **入口**：家长端 `MainActivity` 的「数据」栏或设置里加一个受 PIN 保护的「儿童闯关首页」入口（跳到 `KidsHomeActivity`）；孩子日常直接从桌面/快捷方式进儿童页，不经过家长 PIN。
- **返回**：儿童页提供「家长模式」文字链（11sp SUB，角落），点走 `PinGate` 进家长端——复用现有门禁，孩子无法自己进。

### 6.3 成就感的三个具体落点

1. **数字可见**：首页三大数据格 + 进度条让孩子每次看到"我在进步"。
2. **即时庆祝**：答对弹 `🎉 太棒了！`，通关解锁新关时整屏撒 emoji 星（几个 `TextView` 飞入动画）。
3. **社交激励**：排行榜"我排第 N 名 + 超过了 87% 小朋友"，像微信步数一样给同侪参照。

### 6.4 无障碍与减少动画（AA 合规）

- 所有文字对比度按 §5.5 达标；触摸目标 ≥48dp。
- 头像/名次 emoji 旁必须有文字（emoji 不可替代信息）：如「🥇 第1名」而非只有 🥇。
- 减少动画：动画前判断
  ```java
  float scale = android.provider.Settings.Global.getFloat(
      ctx.getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
  if (scale > 0f) { view.animate()...; }  // 否则直接设终态
  ```
- 焦点顺序：设置卡内按 名字 → 头像 → 年级 → 保存；每组 `setNextFocusDownId`。

---

## 7. 落地清单（给开发的顺序）

1. 新建 `UiKids.java`（§5.2 常量）。
2. 新建 `KidPrefs.java`（§5.6 存储）。
3. `KidsHomeActivity`：按 §1 搭 UI，接 `QuestionBank` 取三科进度数据。
4. `KidsLevelActivity`（关卡选择 + 复用 `QuizActivity` 内核按 §2 加皮肤）。
5. `KidsRankActivity`：按 §3，榜单数据接后端（年级+科目分榜，字段 `levelsPassed` / `correctRate`）。
6. 家长端 `MainActivity` 加入口 + PIN 门禁（§6.2）。
7. 按 §5.5 做一轮对比度走查、按 §6.4 做减少动画与触摸目标走查。

> 所有页面严格无 XML 布局、无图片资源、无自定义字体；形状用 `GradientDrawable`，图标用 emoji 字符。可直接照上文结构写 Java。

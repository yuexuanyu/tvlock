# 答题锁 · 老师出题 Skill 安装与使用手册

> 适用对象：给孩子用「答题锁 / 知守」的老师（或家长）。
> 这个 Skill 装在 **WorkBuddy** 里，作用是：你说一句话，它按教材或知识点生成练习题、自校验答案、给出一条导入命令；执行那条命令，题目就变成孩子端「老师布置的关卡」。
> 服务端地址：`https://erazer-msfv41qq.tail77240e.ts.net`
> 更新时间：2026-11-22（新增「九、发布到 WorkBuddy 官方技能市场」——给想把它分享给所有老师的作者）

---

## 一、它是什么 / 不是什么

- ✅ 是一个 WorkBuddy 的 **Skill（技能说明书）**，一个 `SKILL.md` 文件，不是 App、不用装 APK。
- ✅ 装好后，在 WorkBuddy 对话里说「帮我出5道三年级乘法题」就会自动按流程出题。
- ❌ 它**不会自己把题目存进系统**。最后要你复制它给的那条命令、填上 admin token、执行一下才入库（这是故意的，防止 AI 乱改题库）。

整个流程一句话：
**WorkBuddy 出题 → 复制 curl 命令 → 填 token 执行 → 孩子端看到关卡。**

---

## 二、安装

### 2.1 装到老师自己的 WorkBuddy（老师照做）

Skill 就是一个文件夹，里面一个 `SKILL.md`。装法：

1. 拿到 `SKILL.md` 文件（源文件在项目的 `skills/tvlock-teacher-quiz/SKILL.md`，可直接发给老师）。
2. 在电脑上建目录（macOS / Linux）：
   ```bash
   mkdir -p ~/.workbuddy/skills/tvlock-teacher-quiz
   ```
   Windows 对应目录是 `C:\Users\你的用户名\.workbuddy\skills\tvlock-teacher-quiz`。
3. 把 `SKILL.md` 放进这个目录，最终路径应是：
   ```
   ~/.workbuddy/skills/tvlock-teacher-quiz/SKILL.md
   ```
4. **重启 WorkBuddy**（新装的 skill 要重启才会被扫进技能列表）。
5. 验证：新开一个对话，输入「出5道三年级数学乘法题」。如果它开始问你「按课本单元出还是按知识点出」或确认参数，说明 skill 命中了。

> Windows 用户如果找不到 `.workbuddy` 目录：它是隐藏文件夹，在文件管理器地址栏直接输入 `%USERPROFILE%\.workbuddy\skills` 回车即可。

### 2.2 当前状态（本地这台机器）

已经替你装好了：
- 源：`/Users/yxy/Projects/tvlock/skills/tvlock-teacher-quiz/SKILL.md`
- 安装位置：`/Users/yxy/.workbuddy/skills/tvlock-teacher-quiz/SKILL.md`
- 234 行，YAML 头（name + description + 触发词）齐全，和目录里现有自定义 skill 结构一致。

**剩下要你做的**：重启 WorkBuddy，然后按 2.1 第 5 步验证一次。（skill 在 WorkBuddy 里真正跑起来这一步，只能在 WorkBuddy 界面触发，我没法替你点。）

### 2.3 更新 / 卸载

- 更新：用新版 `SKILL.md` 覆盖原文件，重启 WorkBuddy。
- 卸载：删掉整个 `~/.workbuddy/skills/tvlock-teacher-quiz/` 文件夹，重启。

---

## 三、使用前要准备的两样东西

### 3.1 admin token（导入题目要用）

Skill 生成的导入命令里有一个占位符 `<老师的admin token>`，**必须自己填**，不要留着占位符执行，也不要让 AI 猜。

这个 token 是服务端管理口令，向系统管理员（部署答题锁的人）索取。它只在本机命令行里用来导入题目，不要发到群里、不要写进公开文档。

### 3.2 一个工作空间文件夹（按教材出题才需要）

如果用「按教材单元出题」模式，建议在 WorkBuddy 里固定用一个文件夹（名字随意，比如 `教学资料`）当工作空间：
- 教材 PDF 下载后都放这里；
- 出题时在同一个空间里对话，AI 能直接读到教材原文；
- 按学科分文件夹攒着，下次不用重下。

只按知识点出题（模式 A）不需要这个。

---

## 四、使用

### 4.1 两种模式怎么选

| 你说的话里有 | 走的模式 | 题目来源 |
|---|---|---|
| 「教材 / 课本 / 人教版 / 统编版 / 人教PEP / 第X单元 / Unit X」 | **模式 B 按教材** | 先下载国家中小学智慧教育平台的电子教材，读原文再出 |
| 只有「三年级数学」「两位数乘法」这类 | **模式 A 按知识点** | AI 直接按知识点生成 |
| 拿不准 | 它会问你一句 | 你选一个即可 |

### 4.2 模式 A：按知识点出题（最快）

**复制这段话术改一改发给它：**

> 帮我出 5 道三年级数学题，知识点是两位数乘一位数，难度中等。

它会（必要时）确认 5 个参数，缺失的用默认值：

| 参数 | 默认 |
|---|---|
| 科目 | 数学 |
| 年级 | 三年级 |
| 知识点 | 你指定的 |
| 难度 | 中（低/中/高对应不同章节顺序） |
| 数量 | 4 |

然后输出**纯 JSON 题目数组**，并逐题自检：4 个选项、答案下标 0–3 且指向正确、数量对、年级知识点对。

**接着它会给一段导入命令**，长这样（把 `题目JSON数组` 换成它生成的实际内容）：

```bash
curl -sS -X POST "https://erazer-msfv41qq.tail77240e.ts.net/admin/ai/confirm" \
  -H "X-Admin-Token: 你的admin token" \
  -H "Content-Type: application/json" \
  -d '{
    "title": "两位数乘一位数练习",
    "subject": "数学",
    "grade": "三年级",
    "kp": "两位数乘一位数",
    "questions": [ 这里换成它生成的题目JSON数组 ]
  }'
```

在你电脑终端执行，返回里有 `practice_id` 就成了。

### 4.3 模式 B：按教材单元出题（更贴孩子课本）

**话术示例：**

> 按教材出题：统编版语文五年级上册，第四单元，出 5 道。

它会：
1. **先钉死三件事**：出版社/版本、年级册次、科目。没说清就问你一次（一次问完，不反复纠缠）。
2. **去国家中小学智慧教育平台下载教材 PDF**，下载前逐本核对出版社/版本/册次，**绝不拿相近版本凑数**。
3. 读教材原文，翻目录找到你说的单元；如果你记错单元号（比如其实是 Unit 3），它会按教材真实的出，并告诉你。
4. 只出这个单元范围里的题，词汇句型贴合教材难度，不重复、不拔高。
5. 自校验答案下标，最后给导入命令（同 4.2）。

**一次下齐一学期**也可以：

> 帮我把五年级上册的语文（统编版）、数学（人教版）、英语（人教PEP）三本教材都下下来，放在教学资料文件夹。

它会逐本核对版本册次，按学科分文件夹存；哪本找不到会单独告诉你，不拿别的版本顶替。

### 4.4 导出打印版（可选）

如果你要纸质练习卷，可以加一句：

> 顺便生成学生卷和答案卷，A4 排版方便打印。

它会出两个文档：学生卷只有题目、答案卷带详细解析。

---

## 五、导入后：孩子端怎么看到

导入成功（返回 `practice_id`）后，孩子打开答题锁 App：
- 首页会出现「📌 老师布置的关卡」区域；
- 点对应关卡（标题就是你导入命令里的 `title`）即可开做；
- 关卡里的题目按你出的顺序/难度出现，答完有对错统计。

老师这边可以在服务端看汇总/明细（学生、对错、选错哪项、耗时、错题本）。

---

## 六、另一条路：网页直接出题（不装 Skill 也行）

不想装 Skill 的老师，可以用浏览器网页版：

```
https://erazer-msfv41qq.tail77240e.ts.net/teacher/quiz?token=<你的admin token>
```

手机浏览器打开即可：
1. 填科目/年级/知识点/数量；
2. 点「📋 复制提示词」→ 去豆包等 AI 粘贴 → 把结果粘回「手工粘贴」框；
   （或点「🤖 AI 生成题目」，需服务端配了 AI 地址+Key，当前默认关闭）
3. 预览题目、可改题干/选项/答案；
4. 填关卡名 →「✓ 生成关卡」。

手工粘贴这条路永远可用，不依赖 AI 直连配置。

---

## 七、常见问题排查

| 现象 | 原因 / 解决 |
|---|---|
| 说完出题的话，WorkBuddy 没按 skill 走 | 没重启 WorkBuddy，或 `SKILL.md` 路径不对。确认在 `~/.workbuddy/skills/tvlock-teacher-quiz/SKILL.md`，重启。 |
| Token 问题 / 导入报 403 | `X-Admin-Token` 填错或用了占位符。向管理员索取正确 token，别让 AI 编。 |
| 导入返回里题目数不对 | AI 可能没严格按 4 选项/纯 JSON 输出；让它重出并强调"每道题恰好4个选项、answer 是0基下标、纯JSON不要代码块"。 |
| 孩子端看不到关卡 | ①确认导入返回了 `practice_id`；②孩子端「老师布置」区是异步加载，重启 App 等几秒；③确认孩子已用班级码绑定了你的班级。 |
| 教材下载不到某版本 | 国家平台确实没有该版本，skill 会明确告诉你并建议改用模式 A 按知识点出。 |
| 按教材出的单元号和你记的不一样 | skill 按教材里真实单元出，并会告诉你差异——这是对的，不是 bug。 |

---

## 八、约束与版权（务必遵守）

- 题目要准确：题干、答案、解析尤其 `answer` 下标必须核对。
- 适合小学生：语言简单、贴近生活、不超纲。
- 保护隐私：题目里不要出现真实人名、学校名。
- 不编造：知识点超出小学范围、教材里没有的单元，明确说没有，不要自己编。
- **教材版权**：国家中小学智慧教育平台教材面向个人教学学习免费开放，自己备课/给孩子预习没问题；但**不得分发**（不转发、不传公开网盘）、**不得售卖**。老师问"能不能发群里"，答案是不能发，但可以按教材出练习题给孩子做。

---

## 九、发布到 WorkBuddy 官方技能市场（作者操作，普通老师可跳过）

想把「答题锁老师出题助手」分享给**全国所有 WorkBuddy 用户**、让老师在客户端「技能市场」里直接搜到安装，走腾讯官方的 **WorkBuddy 开放平台**（`https://open.workbuddy.cn/`，腾讯云备案，纯国内，可实名认证个人发布）：

### 9.1 准备工作（作者本人做，agent 无法代登录/代人脸）
1. 打开 `https://open.workbuddy.cn/`，用 WorkBuddy/QQ/微信账号登录。
2. 首次发布需**实名认证**：个人认证只要中国大陆二代身份证 + 本人实名手机 + 邮箱 + 手机人脸，无需营业执照。一个身份证全平台只能认证一个个人主体。若走企业认证才需要营业执照。
3. 认证通过后到「设置 → 开发者信息」填一个开发者昵称，才能发布资产。

### 9.2 上传技能包
1. 左侧菜单进「发布管理」→「技能」→「添加技能 / 创建技能」。
2. 上传技能包 zip：**`skills/tvlock-teacher-quiz.zip`**（本仓库已备好，解压第一层是 `tvlock-teacher-quiz/SKILL.md`，frontmatter 已按开放平台要求补齐 display_name/display_name_en/description_zh/description_en/version/author/examples 等字段）。
   - 需要重新打包：`cd 仓库根目录 && python3 -c "import zipfile; z=zipfile.ZipFile('skills/tvlock-teacher-quiz.zip','w',zipfile.ZIP_DEFLATED); z.write('skills/tvlock-teacher-quiz/SKILL.md','tvlock-teacher-quiz/SKILL.md'); z.close()"`
3. 平台自动解析 zip 生成技能 ID。若解析失败：对照官方文档 https://open.workbuddy.cn/docs/skill 的「技能基础结构」检查 SKILL.md；仍不行发邮件 `openworkbuddy@tencent.com` 或扫开放平台首页社群二维码。
4. 填市场展示信息：展示名「答题锁老师出题助手」、分类（教育/效率）、头像、服务类目（1–5 个）、中英文简介（frontmatter 里已写好，可直接用）。
5. 提交审核。审核通过后，全国用户在 WorkBuddy 客户端「专家·技能·连接器 → 技能 → 技能市场」搜「答题锁」或「老师出题」即可安装。

### 9.3 注意
- **不要走 ClawHub / clawhub.ai**（那是 OpenClaw 的国际站，国内网络常打不开、且不是 WorkBuddy 官方市场）；也不要指望 CodeBuddy 官方市场（那是腾讯审核制仓库，个人 skill 不直接收）。国内可搜索安装的唯一正确渠道 = WorkBuddy 开放平台。
- 国区镜像 `cn.clawhub-mirror.com` 是只读的，不能发布。
- 发布是**作者实名认证后的网页操作**，本手册和 zip 只帮你把材料准备齐；真正上传要点人脸、填身份证，只能作者本人完成。

### 9.4 官方链接
- 开放平台：<https://open.workbuddy.cn/>
- Skill 规范：<https://open.workbuddy.cn/docs/skill>
- 入驻/实名认证指南：<https://open.workbuddy.cn/docs/onboarding>

---

## 附：一句话速查

- 装：`~/.workbuddy/skills/tvlock-teacher-quiz/SKILL.md`，重启 WorkBuddy。
- 用：「出5道三年级数学乘法题」/「按统编版语文五上第四单元出5道题」。
- 导入：复制它给的 curl，填 admin token，终端执行。
- 看题：孩子端首页「老师布置的关卡」；或用网页 `/teacher/quiz?token=...`。
- 发布到全国市场（作者）：`open.workbuddy.cn` 实名认证 → 上传 `skills/tvlock-teacher-quiz.zip` → 审核通过后老师在技能市场搜「答题锁」安装。详见第九节。

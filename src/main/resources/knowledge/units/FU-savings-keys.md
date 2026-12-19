# 节降成本配置键说明（FU-savings-keys）

## 元数据头

| 字段 | 值 | 来源 |
|---|---|---|
| 单元 ID | `FU-savings-keys` | `SavingsConfigKeys.java` |
| 功能点 | 节降成本配置键（46 键）语义说明 | `globalSettings.json` savings.keyInfo、`SavingsConfigKeys` javadoc |
| menuPath | **全局配置 → 节降成本** | `menu.ts:328`、`GlobalSettingsView.vue` |
| URL | `/settings/global?tab=savings` | `router/index.ts:294` |
| 可见角色 | admin（ops 置灰可见，修改需 admin） | `menu.ts:330-333` |
| 可见角色码 | `admin` | 机器可读：admin |
| 权限码(机器可读) | `system:accounts:manage` | 机器可读：system:accounts:manage |
| 拒绝策略码 | `deny-user-ops` | 机器可读：deny-user-ops（非管理员命中即剔除） |
| 角色不符口径 | 提问者不是管理员（user 或 ops）时，不得给出本功能点的键值清单与调整建议；回答：「这是管理员专属配置，仅管理员可查看和修改，请联系系统管理员处理」。 | 本文件（读越界兜底文案） |
| 形态差异 | trunkline.savings.* 键在 OSS 与企业形态均存在；企业形态另有计费审计类键（高级计价） | `SavingsConfigKeys.java` |
| 适用版本 | ≥ v3.5 | — |
| owner | 待指派 | — |
| updated | 2026-12-19 | — |
| 面向覆盖 | 每个键的名称 · 语义 · 调整方向 · 生效方式 | 本文件 |

## 是什么 / 给谁用

**一句话结论**：本单元逐键解释「全局配置 → 节降成本」里的 **46 个配置键**——每个键是什么意思、调大/调小分别有什么效果、改完多久生效。用户问"把某某调整后会有什么影响"时，按本表回答，不确定的方向就说不确定，**禁止编造**。

## 怎么进

- 菜单路径：**全局配置 → 节降成本**（`/settings/global?tab=savings`）；
- 修改需 admin；ops 只读入口置灰可见。

## 怎么用 / 怎么配（46 键语义表）

**生效方式**：A 类/B 类为**热改**（保存即生效，多副本以 Redis 为事实源；B 类重启后回落 DB 基线）；C 类为**冷生效**（重启后生效）。当前值以页面上显示的为准——AI 回答时应把表中的语义与「当前配置」给出的实际值结合说明。

### A 类（4 键，热改总闸）

| 键 | 名称 | 说明与调整方向 |
|---|---|---|
| `trunkline.savings.routing.enabled` | **自动换模型省钱** | 允许网关自动把请求换到更便宜的模型来降低成本。关闭后所有请求都按指定的模型执行，不再自动换。只有开/关，无"调大调小"。 |
| `trunkline.savings.fallback.price-guard.enabled` | **降级不亏本守卫** | 主模型故障自动切备用模型前，先核对换过去是否真的更省钱——不划算就放弃切换，宁可报错也不多花钱。只有开/关。 |
| `trunkline.savings.capability-floor.enabled` | **模型能力下限校验** | 换便宜模型前先确认它的能力够用（不能为了省钱把复杂任务交给弱模型）。关闭后只看价格不看能力。只有开/关。 |
| `trunkline.savings.governance.kill-switch.feature` | **节降功能状态** | 节降体系总闸，三档枚举：`LIVE`=正常运行；`HUMAN_ONLY`=暂停自动动作、只给人工建议；`HALTED`=一键停止所有自动节降。不是数值键，无调大调小。 |

### B 类（21 键，热改参数；重启回落 DB 基线）

| 键 | 名称 | 说明与调整方向 |
|---|---|---|
| `trunkline.savings.cache.semantic.threshold-high` | **语义缓存命中上限（相似度）** | 新问题与缓存里的历史问题相似度超过该值时，直接复用缓存答案，不再真实调用模型（1=完全相同）。调大→命中更少、省得少但答案更贴近原答案；调小→命中更多、省得多但可能答非所问。 |
| `trunkline.savings.cache.semantic.threshold-low` | **语义缓存候选下限（相似度）** | 相似度高于该值的历史答案才作为候选进入二次确认，低于则直接真实调用（应低于上限值）。调整方向与上限键同理。 |
| `trunkline.savings.fallback.max-fallback-attempts` | **降级链最大尝试次数** | 主模型故障时最多顺降级链试几个备用。调大→成功率↑但每跳都可能多花钱、延迟↑；调小→更快放弃。 |
| `trunkline.savings.fallback.max-fallback-cost-ratio` | **降级成本上浮比** | 允许换到的备用模型比主模型贵的上限比例。调大→可用性优先、允许更贵的备选；调小→成本优先、更易放弃切换。 |
| `trunkline.savings.governance.anomaly.mode` | **异常处置模式** | 异常事件的处置档位（枚举），具体档位以页面下拉为准。 |
| `trunkline.savings.governance.approval.threshold-ratio` | **审批阈值比例** | 超过该比例的操作需要人工审批。调大→更多操作免审批；调小→更多操作要审批。 |
| `trunkline.savings.governance.credit.ttl-hours` | **额度有效期（小时）** | 额度记录的有效期。调大→有效期更长。 |
| `trunkline.savings.guard.max-token-inflation` | **token 膨胀上限** | 容忍的 token 膨胀上限比例（调大→容忍更多膨胀；调小→更严格）。该键待步骤二接线后才实际生效。 |
| `trunkline.savings.guard.min-payback-turns` | **最小回本轮数** | 换档回本评估的最小轮数参数。调大→对换档更保守；调小→更积极换档。 |
| `trunkline.savings.guard.min-saving-ratio` | **最低省钱比例** | 换便宜模型预计至少要省这个比例的钱才允许换（0.3 = 至少省 30%）。调大→更难触发换档；调小→更容易换档。 |
| `trunkline.savings.governance.batch.max-items` | **批量单批上限** | 批量合并的单批请求个数上限。调大→批量价更省但单批延迟↑；调小→延迟低、省得少。 |
| `trunkline.savings.governance.budget.threshold-percent` | **预算告警线（%）** | 当月花费达到预算的这个百分比时开始告警（80 = 用到 80% 提醒）。调大→告警更晚、刹车距离短；调小→更早提醒。 |
| `trunkline.savings.governance.chargeback.markup-ratio` | **内部结算加成比** | 内部结算（chargeback）的加成比例。调大→内部计费金额↑；调小→↓。 |
| `trunkline.savings.governance.whitelist.mode` | **白名单模式** | 白名单的生效模式（枚举），取值以页面下拉为准。 |
| `trunkline.savings.governance.dedup-ttl-seconds` | **相同请求合并时间窗（秒）** | 判定"同一瞬间相同请求"的时间窗。调大→更长时间窗内相同请求共享一次调用结果。 |
| `trunkline.savings.governance.loop-threshold` | **环路阈值** | 换档/重试环路检测的触发阈值。调大→更晚判定为环路；调小→更早打断循环。 |
| `trunkline.savings.governance.cost-preflight.threshold-ratio` | **成本预检拦截阈值** | 发送前成本预检的拦截比例。调大→拦截更少；调小→拦截更严。 |
| `trunkline.savings.governance.approval.auto-escalate-hours` | **审批自动升级（小时）** | 审批超时自动升级的等待时长。调大→升级更慢；调小→更快升级。 |
| `trunkline.savings.governance.input-compression.keep-recent-turns` | **精简保留轮数** | 长对话精简时保留原文的最近轮数。调大→上下文更完整、省得少；调小→省得多、丢上下文风险↑。 |
| `trunkline.savings.governance.session-boundary.cache-hot-threshold` | **会话边界缓存热度阈值** | 会话边界整理时的缓存热度判定参数。 |
| `trunkline.savings.governance.anomaly.whitelist.*` | **异常白名单（键族）** | 按账号/密钥配置的白名单键族，命中者不触发异常告警。带 `.*` 通配，非单值键。 |

### C 类（21 键，冷生效——改完需重启）

| 键 | 名称 | 说明与调整方向 |
|---|---|---|
| `trunkline.savings.cache.semantic.enabled` | **语义缓存** | 把问过的问题答案存起来，遇到相同或意思相近的问题直接复用，不再重复计费调用模型。只有开/关。 |
| `trunkline.savings.classifier` | **请求复杂度分级器** | 判断每个请求是简单还是复杂的内置算法。复杂度决定了能否安全换到便宜模型。 |
| `trunkline.savings.governance.anomaly-detection.enabled` | **异常用量检测** | 监控各账号调用量，突然暴涨等异常情况自动预警，防止 bug 或滥用烧钱。只有开/关。 |
| `trunkline.savings.governance.cost-preflight.enabled` | **发送前成本预检** | 请求发出前先估算这一次要花多少钱，超出预期就先拦下来。只有开/关。 |
| `trunkline.savings.governance.task-attribution.enabled` | **任务成本归因** | 按业务任务类型（如翻译、摘要）给每笔调用打标，月底能看清钱花在哪个任务上。只有开/关。 |
| `trunkline.savings.output.max-tokens-by-task.enabled` | **按任务限制输出长度** | 总开关：防止个别任务生成超长回答白花钱。开启后按 `output.max-tokens-by-task.{task}` 键族里配置的长度上限截断。只有开/关。 |
| `trunkline.savings.output.max-tokens-by-task.{task}` | **按任务输出上限（键族）** | 为指定任务类型设置最大输出 token 数，如 `output.max-tokens-by-task.summary=500`。调大→该任务回答更完整、更贵。 |
| `trunkline.savings.output.schema-validation.enabled` | **输出格式校验** | 模型返回结果不符合约定格式时自动纠正或重试，避免调用方拿到废结果还得再调一次。只有开/关。 |
| `trunkline.savings.prompt-cache.enabled` | **提示词缓存计费** | 复用系统提示词（每次请求都带的那段固定内容）的缓存计费，重复场景显著省钱。只有开/关。 |
| `trunkline.savings.provider-price-routing.enabled` | **供应商比价路由** | 同一个模型有多家供应商提供时，优先选报价便宜的。只有开/关。 |
| `trunkline.savings.governance.bill.price-table-version` | **账单价格表版本** | 出账单时使用的价格表版本号，用于事后对账与价格调整追溯。 |
| `trunkline.savings.governance.downgrade-notice.enabled` | **降级告知** | 请求被自动换到更便宜模型时，在响应里注明一声，让调用方知道用的是哪个模型。只有开/关。 |
| `trunkline.savings.governance.health-first.enabled` | **稳定优先** | 模型最近频繁出错时，优先保证请求成功（用稳定的贵模型），而不是省钱。只有开/关。 |
| `trunkline.savings.governance.inflight-dedup.enabled` | **相同请求合并** | 同一瞬间收到多个一模一样的请求时只真正调用一次，结果共享给所有等待方。只有开/关。 |
| `trunkline.savings.governance.input-compression.enabled` | **长对话自动精简** | 对话历史太长时自动摘要压缩后再发给模型，省输入 token 费用。只有开/关。 |
| `trunkline.savings.governance.price-tag.enabled` | **响应价格标签** | 在每次响应头里附上本次调用的价格明细，方便调用方自行记账。只有开/关。 |
| `trunkline.savings.governance.saving-attribution.enabled` | **省钱账本** | 记录每次自动降档实际省了多少钱（原始模型价 − 实际模型价），企业报表的数据来源。只有开/关。 |
| `trunkline.savings.governance.session-boundary.enabled` | **会话边界整理** | 会话结束时整理缓存与计数，让下一次会话从更省的状态开始。只有开/关。 |
| `trunkline.savings.governance.showback.enabled` | **用量报表** | 按团队/项目生成「花了多少」的账单展示报表（与省钱账本并列，一个算支出一个算节省）。只有开/关。 |
| `trunkline.savings.governance.health-first.drop-params.enabled` | **稳定优先时丢弃高级参数** | 降级到不支持的模型时，自动去掉它不认识的高级参数，避免因参数不兼容而报错。只有开/关。 |
| `trunkline.savings.governance.batch.enabled` | **批量合并** | 把多个小请求合并成一批送进支持批量的模型接口，按批量价计费更便宜。只有开/关。 |

## 出问题怎么办

| 现象 | 处置 |
|---|---|
| 改了 C 类键没生效 | C 类冷生效，需重启网关 |
| 改了 B 类键重启后回到旧值 | B 类重启回落 DB 基线，属预期行为；要固化请改 DB 基线 |
| AI 不确定某个键的调整方向 | 按本表语义如实回答；表中未写方向的键就说明"建议结合页面说明评估"，禁止编造 |

## 锚点

- **正式名**：节降成本配置键说明
- **别名/口语**：节降键、省成本配置、节降配置项、改它会怎样、调大会怎样、调小会怎样、这个配置是干嘛的
- **键路径别名**（问句里出现任一片段即精确命中本单元）：kill-switch.feature、routing.enabled、price-guard.enabled、capability-floor.enabled、semantic.threshold-high、semantic.threshold-low、max-fallback-attempts、max-fallback-cost-ratio、anomaly.mode、anomaly-detection.enabled、approval.threshold-ratio、auto-escalate-hours、credit.ttl-hours、max-token-inflation、min-payback-turns、min-saving-ratio、batch.max-items、batch.enabled、budget.threshold-percent、chargeback.markup-ratio、whitelist.mode、dedup-ttl-seconds、loop-threshold、cost-preflight、bill.price-table-version、downgrade-notice.enabled、health-first、inflight-dedup、input-compression、price-tag.enabled、saving-attribution.enabled、session-boundary、showback.enabled、task-attribution.enabled、max-tokens-by-task、schema-validation、prompt-cache.enabled、provider-price-routing、classifier
- **中文键名**（正文已加粗，自动进锚点）：自动换模型省钱、降级不亏本守卫、模型能力下限校验、节降功能状态、语义缓存命中上限、语义缓存候选下限、降级链最大尝试次数、降级成本上浮比、异常处置模式、审批阈值比例、额度有效期、token 膨胀上限、最小回本轮数、最低省钱比例、批量单批上限、预算告警线、内部结算加成比、白名单模式、相同请求合并时间窗、环路阈值、成本预检拦截阈值、审批自动升级、精简保留轮数、异常白名单、语义缓存、请求复杂度分级器、异常用量检测、发送前成本预检、任务成本归因、按任务限制输出长度、输出格式校验、提示词缓存计费、供应商比价路由、账单价格表版本、降级告知、稳定优先、长对话自动精简、响应价格标签、省钱账本、会话边界整理、用量报表

## 起草与审核留痕

- 起草：AI（2026-12-19），素材来源 `globalSettings.json` savings.keyInfo（29 条人工口径）+ `SavingsConfigKeys.java` javadoc（46 键清单）+ `AssistantOrchestrator` 白名单事实（当前值随 Prompt 注入）。
- 待人工审核方向性描述；未写"调整方向"的键表示方向不明确或枚举型，AI 应如实说明而不是编造。

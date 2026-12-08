# 持久化實體設計規格書 (Entity Design Specification)

> **文件版本**：v2.0.0  
> **更新日期**：2026-12-09  
> **涵蓋範圍**：`com.example.demo.infra.persistence.entity` 全專案持久化實體  
> **架構基準**：[AGENTS.md](../../.agents/AGENTS.md)（Clean Architecture / Hexagonal Architecture / Anti-Corruption Layer）

---

## 一、 Entity 建模定位與核心設計原則

在開始檢視個別實體之前，必須先確立本專案中 Entity 的**架構定位**與**建模邊界**：

### 1. 為何定位為基礎設施持久化實體，而非 DDD Aggregate Root？
- 本模組（`customized-validation-module`）本質上是**通用驗證中介組件**，並非承載特定領域流程（如訂單、庫存）的業務微服務。
- 系統中的「工作表對映」、「欄位對映」與「驗證策略」屬於**規則中繼資料（Metadata / Configuration Model）**，其核心價值在於驅動驗證引擎運作，而非維護複雜的業務狀態機或發布領域事件。
- 因此依循架構收斂決策（詳見 [REFACTORING_SCOPE_CHECKLIST.md](../records/REFACTORING_SCOPE_CHECKLIST.md)），所有 Entity 統一歸屬基礎設施層 `infra.persistence.entity`，避免以 JPA 與 Lombok 汙染內層。

### 2. 嚴格的實體隔離原則（Zero Entity Leakage）
- ORM 實體**禁止跨越 `infra` 邊界**：應用層 Port（`port/in`, `port/out`）與表現層（`iface`）完全看不見任何 `@Entity` 類別。
- 實體與應用層不可變資料載體（`application.shared.dto` / `command`）之間的映射，一律由專屬組裝器（`infra.assembler`）承擔，保持 Entity 專注於持久化結構與欄位約束。

### 3. 採用「鬆耦合邏輯關聯」，刻意排除 JPA 物件圖關聯
本專案 3 個實體之間**完全不使用 `@OneToMany` / `@ManyToOne` / `@JoinColumn` 實體關聯映射**，改由 `templateName`、`sheetCode`（`templateSheetName`）與 `fieldCode`（`mappingFieldName`）建立**邏輯關聯**，背後有四項關鍵設計考量：
1. **支援漸進式導入與向下相容**：允許只設定 `ValidationPolicy` 而不設定 `TemplateSheetMapping` / `TemplateFieldMapping`（舊版直讀模式）。
2. **避免級聯誤刪與 N+1 查詢**：調整工作表對映時不應意外連鎖刪除既有驗證規則；驗證流程以三次精準批次查詢載入所需清單，效能可控。
3. **獨立演進與獨立快取**：三層元資料的異動頻率不同，無關聯實體讓未來引入 Redis 快取（`cv:sheet:*`、`cv:field:*`、`cv:policy:*`）與個別 CRUD 維護更為乾淨。
4. **避免序列化遞迴與 LAZY 初始化例外**：專案已設定 `spring.jpa.open-in-view=false`，無關聯設計可徹底杜絕 `LazyInitializationException`。

---

## 二、 實體模型類別圖 (Entity Class Diagram)

```mermaid
classDiagram
    class YesNo {
        <<enumeration>>
        Y
        N
        +getValue() String
    }

    class TemplateSheetMapping {
        <<Entity>>
        -Long id
        -String templateName
        -String sheetCode
        -String displayName
        -Integer sheetIndex
        -YesNo isRequired
        -YesNo activeFlag
        -LocalDateTime createdTime
        -LocalDateTime updatedTime
    }

    class TemplateFieldMapping {
        <<Entity>>
        -Long id
        -String templateName
        -String templateSheetName
        -String fieldCode
        -String displayName
        -Integer columnIndex
        -YesNo isRequired
        -String dataType
        -YesNo activeFlag
        -LocalDateTime createdTime
        -LocalDateTime updatedTime
    }

    class ValidationPolicy {
        <<Entity>>
        -Long id
        -String type
        -String templateName
        -String templateSheetName
        -String mappingFieldName
        -String rule
        -String expression
        -String errorMessage
        -Integer priorityNo
        -YesNo activeFlag
    }

    TemplateSheetMapping ..> YesNo : isRequired / activeFlag
    TemplateFieldMapping ..> YesNo : isRequired / activeFlag
    ValidationPolicy ..> YesNo : activeFlag

    TemplateSheetMapping "1" ..> "0..*" TemplateFieldMapping : sheetCode -> templateSheetName
    TemplateSheetMapping "1" ..> "0..*" ValidationPolicy : sheetCode -> templateSheetName
    TemplateFieldMapping "0..1" ..> "0..*" ValidationPolicy : fieldCode -> mappingFieldName
```

---

## 三、 個別 Entity 設計詳解

### 3.1 `TemplateSheetMapping` — 工作表層級防腐對映實體

- **類別**：[TemplateSheetMapping.java](../../src/main/java/com/example/demo/infra/persistence/entity/TemplateSheetMapping.java)（資料表：`template_sheet_mapping`）
- **設計意圖**：描述「某一範本下，外部 Excel 頁籤顯示名稱如何映射為系統內部標準工作表代碼」，並定義該工作表是否為解析前置必備條件（Level 1 ACL）。

#### 1. 識別設計（Surrogate Key vs. Natural Key）
- **代理主鍵（Surrogate Key）**：`id`（`Long`, `GenerationType.IDENTITY`）。作為 CRUD API（`PUT/DELETE/GET /{id}`）的穩定識別碼，確保修改 `sheetCode` 或 `templateName` 時不會牽動主鍵變更。
- **業務自然鍵（Natural Key）**：`(templateName, sheetCode)`。同一範本下一個內部工作表代碼只能對應唯一一筆設定；資料庫層透過 `uq_template_sheet` 保護，應用層透過 `existsByTemplateNameAndSheetCode[AndIdNot]` 前置檢核。

#### 2. 屬性職責分群
| 屬性群組 | 欄位 | 設計考量 |
| :--- | :--- | :--- |
| **識別與定位** | `id`, `templateName`, `sheetCode` | 唯一界定該對映所屬範本與系統標準頁籤代碼（長度上限 64）。 |
| **外部防腐對映** | `displayName`, `sheetIndex` | `displayName`（上限 128）容納外部多語系或業務口語頁籤名；`sheetIndex`（0-based, 可空）保留依頁籤位置對齊的擴充能力，但不強制綁定順序，降低使用者調動頁籤順序造成的脆性。 |
| **流程控制與防呆** | `isRequired`（預設 `Y`）, `activeFlag`（預設 `Y`） | 工作表是資料載體的根節點，預設 `isRequired = Y` 以落實「缺表即 Fail-Fast」；透過 `activeFlag` 支援非破壞性暫時停用。 |
| **審計追蹤** | `createdTime`（不可更新）, `updatedTime` | 追蹤對映設定變更時間，支援線上熱維護的稽核需求。 |

#### 3. 不變量與生命週期
- **可變性**：完整可變實體（`@Getter` + `@Setter`），實作 `Serializable`（利於未來放入分散式快取如 Redis）。
- **生命週期**：支援建立（`POST`）、全欄位覆蓋更新（`PUT`）、軟停用（將 `activeFlag` 設為 `N`）與實體刪除（`DELETE`）。

---

### 3.2 `TemplateFieldMapping` — 欄位標題層級防腐對映實體

- **類別**：[TemplateFieldMapping.java](../../src/main/java/com/example/demo/infra/persistence/entity/TemplateFieldMapping.java)（資料表：`template_field_mapping`）
- **設計意圖**：描述「某範本的特定工作表內，外部 Excel 首列中文標題如何正規化為內部標準屬性代碼」，同時定義標題前置必備檢查與欄位型別元資訊（Level 2 ACL）。

#### 1. 識別設計（Surrogate Key vs. Natural Key）
- **代理主鍵（Surrogate Key）**：`id`（`Long`, `GenerationType.IDENTITY`）。
- **業務自然鍵（Natural Key）**：`(templateName, templateSheetName, fieldCode)`。透過三元組合唯一鎖定「範本 ➔ 工作表 ➔ 內部屬性」，允許不同工作表共用相同欄位代碼（例如 `PR_HEADER` 與 `PR_ITEM` 皆可擁有 `prNo`）。

#### 2. 屬性職責分群
| 屬性群組 | 欄位 | 設計考量 |
| :--- | :--- | :--- |
| **識別與階層歸屬** | `id`, `templateName`, `templateSheetName`, `fieldCode` | `templateSheetName` 對應 Level 1 正規化後的 `sheetCode`；`fieldCode` 建議採內部屬性命名（如 CamelCase `unitPrice`），消除後續轉 DTO 的命名阻抗。 |
| **外部防腐對映** | `displayName`, `columnIndex` | `displayName` 記錄外部標題文字；`columnIndex`（1-based, 可空）僅作預期順序參考，標題對映以名稱比對為主，允許外部調整欄位左右順序。 |
| **防呆與型別描述** | `isRequired`（預設 `N`）, `dataType`（預設 `"STRING"`） | 與工作表不同，實務上明細表常含許多備註/輔助選填欄，因此欄位預設 `isRequired = N`，僅對核心必填標題開啟防呆；`dataType`（`STRING`/`NUMBER`/`DATE`）提供資料型別元資訊供未來型別預轉換擴充。 |
| **啟用與審計** | `activeFlag`（預設 `Y`）, `createdTime`, `updatedTime` | 與 `TemplateSheetMapping` 採一致的啟用控制與時間追蹤設計。 |

#### 3. 不變量與生命週期
- **唯一性不變量**：同一 `(templateName, templateSheetName)` 下 `fieldCode` 嚴禁重複；更新時透過 `existsBy...AndIdNot` 排除自身後校驗。
- **可變性與序列化**：完整可變實體，實作 `Serializable`，透過 [TemplateFieldMappingDtoAssembler](../../src/main/java/com/example/demo/infra/assembler/TemplateFieldMappingDtoAssembler.java) 與應用層解耦。

---

### 3.3 `ValidationPolicy` — 策略型檢核規則實體

- **類別**：[ValidationPolicy.java](../../src/main/java/com/example/demo/infra/persistence/entity/ValidationPolicy.java)（資料表：`validation_policy`）
- **設計意圖**：以**單表策略模式（Single-Table Policy Pattern）**統一建模所有動態驗證規則，取代複雜的 JPA 繼承樹（`@Inheritance`），讓規則引擎能在一次查詢中載入整份範本的檢核策略。

#### 1. 單表多型設計（透過 `type` + `rule` 區分行為）
`ValidationPolicy` 並未拆分為 `RowPolicy`、`SheetPolicy`、`VariablePolicy` 三個子類實體，而是以兩個判別欄位（Discriminator）決定引擎執行語意：

| `type` | `rule` | 實體語意角色 | `mappingFieldName` 語意 | `expression` 契約 |
| :--- | :--- | :--- | :--- | :--- |
| `ROW` | `ENFORCE_ROW_VALIDATION` | **單列強制規則**（空值仍驗） | 目標欄位 `fieldCode` | 回傳 `Boolean` |
| `ROW` | 空 / 其他 | **單列選填規則**（遇空白略過） | 目標欄位 `fieldCode` | 回傳 `Boolean` |
| `SHEET` | `VARIABLE` | **上下文變數宣告**（可跨表共享） | 注入 SpEL 的變數名稱 | 回傳任意物件（`List`/`Set`/`Map`） |
| `SHEET` | 空 / 其他 | **整表集合檢核**（如防重複、白名單） | 報錯定位欄位 `fieldCode` | 回傳 `Map<Integer, String>` |

> **設計取捨**：單表設計讓管理人員與 SQL 腳本能用一致的結構維護所有規則、無須處理多表 JOIN；代價是欄位語意具條件相依性（例如 `VARIABLE` 規則不需填寫 `errorMessage`，且 `mappingFieldName` 充當變數名而非欄位名），因此必須仰賴清晰的規格文件與未來的管理層驗證來守護。

#### 2. 屬性職責分群
| 屬性群組 | 欄位 | 設計考量 |
| :--- | :--- | :--- |
| **識別與歸屬** | `id`, `templateName`, `templateSheetName`, `mappingFieldName` | 定位規則所屬範本、工作表與目標欄位（或變數名）；`templateName` 建有索引 `idx_policy_template` 加速一次載入。 |
| **策略分派** | `type`, `rule`, `priorityNo` | 決定規則執行層級、空值處理策略與執行先後順序（確保 `VARIABLE` 先於引用它的規則執行）。 |
| **動態運算與報錯** | `expression`, `errorMessage` | 以 `TEXT` 儲存可擴展的 SpEL 表達式與錯誤訊息模板，支援零部署熱調整商業邏輯。 |
| **啟用狀態** | `activeFlag` | 以 `YesNo` 控制規則啟停。 |

#### 3. 可變性設計特徵
- 不同於兩個 Mapping 實體，`ValidationPolicy` **刻意不提供 `@Setter`**（僅 `@Getter` 與建構子），在程式碼層面呈現「唯讀策略載體（Read-Only Policy Entity）」姿態，僅由 [ValidationPolicyRepository](../../src/main/java/com/example/demo/infra/persistence/repository/ValidationPolicyRepository.java) 載入供驗證引擎消費。

---

## 四、 跨實體共通設計模式

### 1. 主鍵生成策略 (`GenerationType.IDENTITY`)
三個實體皆採用資料庫自增代理鍵 `IDENTITY`，直接對齊 MySQL `AUTO_INCREMENT` 與 H2 測試庫，簡單直觀。若未來擴展為高吞吐量批次寫入（例如一次匯入數千筆規則），可再評估改為 `SEQUENCE` 或雪花 ID 以啟用 Hibernate JDBC Batch Insert。

### 2. 共用純值物件列舉 (`YesNo`)
所有布林語意旗標（`isRequired`、`activeFlag`）均不使用原生 `boolean`/`TINYINT`，而統一採用應用層純 Java 列舉 [YesNo](../../src/main/java/com/example/demo/application/shared/vo/YesNo.java) 搭配 `@Enumerated(EnumType.STRING)` 存為 `'Y'`/`'N'`：
- 兼顧企業資料庫（ERP / SCM 常見 `CHAR(1)` `Y/N` 慣例）的可讀性。
- 徹底避免 `EnumType.ORDINAL` 因列舉順序異動導致歷史資料語意錯亂的風險。

### 3. 軟停用 (`activeFlag`) 與實體刪除並存
對映規則與驗證策略屬於系統元資料，線上維運時常需要「暫時停用某欄位或規則觀察影響，必要時再重新啟用」，因此三個實體皆設計 `activeFlag`；同時對誤建的設定仍保留物理刪除（`DELETE`）能力，不引入過重的 Soft-Delete Hibernate Filter 複雜度。

---

## 五、 現行 Entity 設計檢視與演進方向 (Design Review)

從 Entity 設計一致性與長期可維護性檢視，目前三個實體存在以下五項值得優先演進的設計缺口：

| 優先級 | 設計議題 | 現況落差 | 建議演進方向 |
| :---: | :--- | :--- | :--- |
| **P0** | **`ValidationPolicy` 執行期契約落差** | Entity 雖設計了 `activeFlag` 與 `priorityNo`，但 `ValidationPolicyRepository.findByTemplateName` 查詢時並未過濾 `activeFlag = Y` 也未依 `priorityNo ASC` 排序，導致這兩個屬性在執行期未真正發揮設計意圖。 | 補齊 `findByTemplateNameAndActiveFlagOrderByPriorityNoAsc` 並切換 `ExcelValidatorAdapter` 使用。 |
| **P1** | **JPA 映射宣告與 DDL 不完全對稱** | 1. `ValidationPolicy` 的 `expression` / `errorMessage` 在 MySQL DDL 為 `TEXT`，但 Entity 未宣告 `@Column(columnDefinition = "TEXT")`，在 H2 自動建表會退化為 `VARCHAR(255)`。<br>2. `TemplateSheetMapping` 與 `TemplateFieldMapping` 的唯一鍵約束僅寫在 SQL DDL，未宣告於 `@Table(uniqueConstraints = ...)`。 | 讓 JPA Entity 註解與 SQL DDL 成為對稱的單一規格，確保 H2 測試與 MySQL 生產環境具備一致的資料庫層約束。 |
| **P1** | **跨實體邏輯外鍵命名不一致** | `TemplateSheetMapping` 稱工作表代碼為 `sheetCode`，而 `TemplateFieldMapping` 與 `ValidationPolicy` 卻稱為 `templateSheetName`（易讓新開發者誤以為要填外部中文頁籤名而非正規化後的代碼）。 | 維持資料庫欄位向下相容的前提下，於 Javadoc 與 API `@Schema` 明確標註「填寫正規化後之 `sheetCode`」，若未來進入 v2 Schema 改版可統一收斂為 `sheet_code`。 |
| **P2** | **審計欄位託管與基類抽象** | `TemplateSheetMapping` 與 `TemplateFieldMapping` 的 `createdTime` / `updatedTime` 靠欄位初值與 `DtoAssembler` 手動設值，且 `ValidationPolicy` 尚未納入審計欄位。 | 啟用 JPA `@PrePersist` / `@PreUpdate`（或 Spring Data `@EnableJpaAuditing`），當三個實體皆納入 CRUD 維護時，可評估抽離 `@MappedSuperclass` `BaseAuditableEntity` 消除重複樣板。 |
| **P2** | **併發更新保護與快取序列化** | 1. `ValidationPolicy` 尚未實作 `Serializable`，未來接入 Redis 快取序列化會有障礙。<br>2. 兩個 Mapping 實體尚無 `@Version` 樂觀鎖，多人同時編輯同一筆對映時採 Last-Write-Wins。 | 為 `ValidationPolicy` 補上 `Serializable`（或統一快取不可變 DTO 而非 Entity）；若後台多人共編需求提升，於可變實體加入 `@Version Long version`。 |

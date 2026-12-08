# SpEL 客製驗證核心引擎設計書 (SpEL Validation Engine Design)

> **文件版本**：v1.0.0  
> **建立日期**：2026-12-09  
> **核心元件**：[CustomValidator.java](../../src/main/java/com/example/demo/infra/cv/validator/CustomValidator.java)、[ExcelUtil.java](../../src/main/java/com/example/demo/infra/util/ExcelUtil.java)、[ValidationUtil.java](../../src/main/java/com/example/demo/infra/util/ValidationUtil.java)、[VariableUtil.java](../../src/main/java/com/example/demo/infra/util/VariableUtil.java)

---

## 一、 引擎定位與執行管線總覽

客製驗證核心引擎位於 `com.example.demo.infra.cv`，負責在完成雙層防腐正規化（Sheet + Header Normalization）之後，將記憶體中的標準化試算表矩陣交給 **Spring Expression Language（SpEL）** 進行動態規則評估，並在檢核失敗時精準定位至 Excel 儲存格座標（如 `B3`、`G12`）。

```mermaid
flowchart TD
    IN["InputStream (Excel 二進位串流)"] --> PARSE["ExcelUtil 解析\nreadAllSheets / readExcelData\n轉為 Map&lt;SheetName, List&lt;RowMap&gt;&gt;"]
    PARSE --> L1["Level 1: TemplateSheetNormalizer\n1. 必備工作表檢查\n2. 外部頁籤名 -> 標準 sheetCode"]
    L1 --> L2["Level 2: TemplateHeaderNormalizer\n1. 必備欄位標題檢查\n2. 中文標題 -> 標準 fieldCode"]
    L2 --> CTX["組裝 ContextRoot\nsheetMap + sheetDisplayNameMap + params"]
    CTX --> LOOP["逐工作表執行 CustomValidator.validateExcelData"]

    subgraph Engine ["單一工作表檢核迴圈"]
        TMAP["generateTemplateMap\n建立欄位 -> 欄號 (1-based) 對照表"]
        INIT["initContext\n注入 #sheet, #sheetName, 自訂 params\n反射註冊 ValidationUtil & VariableUtil 函式"]
        BRANCH{"依 ValidationPolicy.type 分流"}
        ROW_P["processRowPolicy (type = ROW)\n逐列求值布林表達式\n非強制規則遇空白自動略過"]
        VAR_P["processSheetPolicy (type = SHEET, rule = VARIABLE)\n求值並注入 context 與 contextRoot.params"]
        SHEET_P["processSheetPolicy (type = SHEET, 其他規則)\n求值回傳 Map&lt;rowIndex, errorMessage&gt;"]

        TMAP --> INIT --> BRANCH
        BRANCH -->|ROW| ROW_P
        BRANCH -->|SHEET + VARIABLE| VAR_P
        BRANCH -->|SHEET 整表檢核| SHEET_P
    end

    LOOP --> Engine
    Engine --> COLLECT["彙整 List&lt;ValidationError&gt;"]
    COLLECT -->|非空| FAIL["拋出 ExcelValidationException (HTTP 422)"]
    COLLECT -->|為空| PASS["驗證通過，放行下游業務"]
```

---

## 二、 試算表解析與資料模型設計

### 2.1 Excel 讀取與解析規則 (`ExcelUtil`)

[ExcelUtil.java](../../src/main/java/com/example/demo/infra/util/ExcelUtil.java) 封裝 Apache POI `XSSFWorkbook`（`.xlsx`）：

1. **讀取模式自動切換**（由 `ExcelValidatorAdapter` 控制）：
   - 若資料庫存在 `template_sheet_mapping` 設定：呼叫 `ExcelUtil.readAllSheets(inputStream)` 讀入所有工作表，交由 `TemplateSheetNormalizer` 過濾與正規化。
   - 若未設定工作表對映（向下相容模式）：從 `ValidationPolicy` 抽出不重複的 `templateSheetName` 清單，呼叫 `ExcelUtil.readExcelData(inputStream, policySheets)` 僅讀取規則有涵蓋的工作表。
2. **列結構假設**：
   - 第 1 列（index `0`）固定視為**標題列（Header Row）**，空白標題會被略過。
   - 第 2 列起（index `1..lastRowNum`）視為資料列，每列以 `LinkedHashMap<String, String>` 保持欄位原始順序。
   - 遇到完全為 `null` 的列（`row == null`）時即停止該工作表的後續掃描。
3. **儲存格型別轉換 (`parseCellValue`)**：
   - `STRING`：直接取字串值。
   - `NUMERIC`：若為整數（`numericValue % 1 == 0`）則轉為 `long` 字串（避免產生 `100.0`），否則轉為 `double` 字串。
   - `BOOLEAN`：`String.valueOf(boolean)`。
   - `BLANK` / 其他型別（含 `FORMULA`）：回傳空字串 `""`。

> **實務注意事項**：
> - 日期欄位在 Excel 中若以原生日期格式儲存，POI 會將其視為 `NUMERIC`（序列數值）。撰寫 `YYYY-MM-DD` 正則校驗時，建議範本將日期欄位設為**文字格式**，或於未來在 `ExcelUtil.parseCellValue` 補充 `DateUtil.isCellDateFormatted(cell)` 判斷。
> - 每列採 `LinkedHashMap` 保存欄位順序至關重要，因為 `CustomValidator.generateTemplateMap` 是依據欄位在 `LinkedHashSet` 中出現的順序（1-based）來反推實體 Excel 欄號（`A`, `B`, `C`...）。

### 2.2 核心上下文與座標定位物件

| 類別 | 職責說明 |
| :--- | :--- |
| [ContextRoot.java](../../src/main/java/com/example/demo/infra/cv/shared/context/ContextRoot.java) | 儲存全部工作表資料 `sheetMap`、當前檢核工作表 `sheet`、當前列 `currentRow`、當前儲存格值 `currentCellValue`、跨規則共享變數 `params`，以及內部代碼轉外部名稱之 `sheetDisplayNameMap`（供報錯時還原中文頁籤名）。 |
| [TemplateLine.java](../../src/main/java/com/example/demo/infra/cv/shared/TemplateLine.java) | 紀錄工作表名稱、欄位代碼與該欄位於試算表中的 1-based 欄號（`dataColumnNum`）。 |
| [ExcelAddressParser.java](../../src/main/java/com/example/demo/infra/cv/parser/ExcelAddressParser.java) | 將 `(row, col)`（皆為 1-based）換算為標準 Excel 座標（如 `(2, 1) -> "A2"`、`(3, 27) -> "AA3"`）。 |

### 2.3 列號偏移換算規則

| 索引概念 | 起始值 | 對應 Excel 第 1 筆資料（第 2 列） |
| :--- | :---: | :---: |
| `dataSheet` List 索引 (`i`) | 0-based | `0` |
| `ValidationError.rowIndex` / `ValidationUtil` 回傳 key | 1-based（資料列序號） | `1` |
| `ExcelAddressParser` 傳入之列號 (`rowIndex + 1`) | 1-based（含標題列偏移） | `2`（例：`A2`, `B2`） |

---

## 三、 驗證策略類型與執行語意 (`ValidationPolicy`)

`CustomValidator` 依照資料庫 `validation_policy` 的 `type` 與 `rule` 欄位分流為三種執行模式：

### 3.1 模式一：單列逐筆檢核 (`type = 'ROW'`)

- **執行範圍**：遍歷當前工作表的每一列（`i = 0 .. dataSheet.size() - 1`）。
- **空值防呆行為**：
  - 當 `rule = 'ENFORCE_ROW_VALIDATION'`：**強制檢核**，即使該欄位為空字串或 `null`，仍執行 SpEL 表達式（適用於必填欄位驗證）。
  - 當 `rule` 為其他值或空字串：**非必填檢核**，若當前欄位為空白（`StringUtils.isBlank`）則直接 `continue` 略過（適用於「有填才驗格式」的選填欄位）。
- **表達式回傳契約**：必須求值為 `Boolean`。只要結果**不等於 `Boolean.TRUE`**（`false` 或 `null`），即判定為檢核失敗。
- **可用 SpEL 內建變數**：
  - `#checkedValue`：當前資料列之目標欄位值（`String`）。
  - `#sheet`：當前工作表所有資料列（`List<Map<String, String>>`）。
  - `#sheetName`：工作表友善顯示名稱（優先取 `template_sheet_mapping.display_name`，無對映則退回 `sheetCode`）。
  - `#excelAddress`：僅於 `error_message` 模板求值時注入（如 `"B3"`）。
  - 前置 `VARIABLE` 策略所注入的所有自訂變數（例如 `#validVendors`、`#headerPoNos`）。

### 3.2 模式二：動態變數注入 (`type = 'SHEET'`, `rule = 'VARIABLE'`)

- **執行行為**：解析 `expression` 並將計算結果存入：
  1. 當前 SpEL `StandardEvaluationContext`（`context.setVariable(mappingFieldName, obj)`）
  2. `ContextRoot.params`（`contextRoot.getParams().put(mappingFieldName, obj)`）
- **跨工作表共享特性**：由於變數同時寫入 `ContextRoot.params`，而下一個工作表初始化 `initContext(contextRoot)` 時會把 `contextRoot.getParams()` 全部載入 SpEL 上下文，因此**前一個工作表宣告的 `VARIABLE` 可直接被後續工作表的規則引用**（例如在 `PO_HEADER` 透過 `#toSet(#sheet, 'poNo')` 投影主檔單號，供 `PO_ITEM` 做跨表外鍵校驗）。
- **常見用途**：
  - 靜態白名單：`{'TWD','USD','EUR','JPY'}`
  - 動態主表外鍵集合：`#toSet(#sheet, 'poNo')`
  - 條件過濾集合：`#toAdjSet(#sheet, 'itemNo', 'activeFlag')`

### 3.3 模式三：整表集合檢核 (`type = 'SHEET'`, `rule != 'VARIABLE'`)

- **執行行為**：對整張工作表執行一次 SpEL 表達式，表達式必須回傳 `Map<Integer, String>`，其中：
  - `Key`：發生違規之資料列序號（1-based，第 1 筆資料為 `1`）。
  - `Value`：該列之錯誤訊息描述。
- **錯誤組裝格式**：引擎將每個 entry 的 key 加 `1` 補齊標題列偏移，換算為實體 Excel 座標並統一格式化為：
  ```text
  SheetName : {displaySheetName}, {excelAddress} 資料檢核發生錯誤，{errorMessage}
  ```

---

## 四、 內建 SpEL 擴充函式庫參考手冊

`CustomValidator.methodRegistration()` 在每次初始化 SpEL 上下文時，會透過反射自動註冊 [ValidationUtil](../../src/main/java/com/example/demo/infra/util/ValidationUtil.java) 與 [VariableUtil](../../src/main/java/com/example/demo/infra/util/VariableUtil.java) 的所有宣告方法，規則中可直接以 `#函式名(...)` 呼叫。

### 4.1 驗證規則函式 (`ValidationUtil`)

| SpEL 函式簽章 | 回傳型別 | 適用策略類型 | 功能說明與注意事項 |
| :--- | :--- | :---: | :--- |
| `#validateDuplicate(#sheet, 'field')` | `Map<Integer, String>` | `SHEET` | 檢查整張工作表指定欄位是否有重複值。**採雙向標記**：發現重複時，會同時將「首次出現的列」與「後續所有重複列」一併回報。`null` 值略過。 |
| `#contains(#list, #sheet, 'field')` | `Map<Integer, String>` | `SHEET` | 檢查整張工作表指定欄位的值是否皆存在於 `#list`（`List<String>`）中。不存在者回報 `欄位 X 的值 'Y' 不存在`。 |
| `#isNumeric(#checkedValue)` | `boolean` | `ROW` | 以正則 `^-?[\d]+(\.[\d]+)?$` 判斷是否為合法數值（支援負數與小數，不含千分位逗號）。 |
| `#isNotNumeric(#checkedValue)` | `boolean` | `ROW` | `#isNumeric` 的反向布林值。 |
| `#isNotNumericWithComma(#checkedValue)` | `boolean` | `ROW` | 先移除逗號 `,` 再判斷是否**非**數值（例如 `"1,250.50"` 會回傳 `false`）。 |
| `#isInteger(#checkedValue)` | `boolean` | `ROW` | **注意歷史反轉語意**：能轉為 `Integer` 時回傳 `false`，無法轉為 `Integer` 時回傳 `true`（等同 `isNotInteger`）。實務上檢核正整數建議優先使用 `#isNumeric(#checkedValue) && #checkedValue.matches('^[1-9]\\d*$')`。 |

### 4.2 集合投影與運算函式 (`VariableUtil`)

| SpEL 函式簽章 | 回傳型別 | 典型用途 |
| :--- | :--- | :--- |
| `#toSet(#sheet, 'field')` | `Set<String>` | 將工作表某欄位投影為保有順序的唯一值集合（`LinkedHashSet`），常用於跨表外鍵對比。 |
| `#toAdjSet(#sheet, 'field', 'flagField')` | `Set<String>` | 僅過濾出 `flagField == "Y"` 的資料列，再投影目標欄位為 `LinkedHashSet`。 |
| `#toList(#sheet, 'field')` | `List<String>` | 將工作表某欄位投影為保有順序的 `ArrayList`（可搭配 `#contains` 使用）。 |
| `#diffSet(#set1, #set2)` | `Set<T>` | 透過 Guava `Sets.difference` 計算差集（`s1 - s2`）。 |
| `#intersectionSet(#set1, #set2)` | `Set<T>` | 透過 Guava `Sets.intersection` 計算交集（`s1 ∩ s2`）。 |
| `#toMap(#sheet, 'keyField', 'valField')` | `Map<Object, Object>` | 將工作表兩欄位轉為 `LinkedHashMap`（相同 key 以後者覆蓋）。 |

---

## 五、 常用 SpEL 規則撰寫範例

### 5.1 單列必填與格式檢核 (`ROW`)

| 檢核場景 | `rule` | `expression` | `error_message` |
| :--- | :--- | :--- | :--- |
| 必填非空 | `ENFORCE_ROW_VALIDATION` | `#checkedValue != ''` | `'SheetName : ' + #sheetName + ', ' + #excelAddress + ' 資料檢核有誤，不可為空'` |
| 正整數 | `ENFORCE_ROW_VALIDATION` | `#isNumeric(#checkedValue) && #checkedValue.matches('^[1-9]\\d*$')` | `'SheetName : ' + #sheetName + ', ' + #excelAddress + ' 資料檢核有誤，必須為正整數'` |
| 大於 0 之數值（含小數） | `ENFORCE_ROW_VALIDATION` | `#isNumeric(#checkedValue) && T(Double).parseDouble(#checkedValue) > 0` | `'SheetName : ' + #sheetName + ', ' + #excelAddress + ' 資料檢核有誤，單價必須大於 0'` |
| 單號編碼正則 (`PO-YYYY-NNNN`) | `ENFORCE_ROW_VALIDATION` | `#checkedValue.matches('^PO-\\d{4}-\\d{4}$')` | `'SheetName : ' + #sheetName + ', ' + #excelAddress + ' 資料檢核有誤，採購單號格式須為 PO-YYYY-NNNN'` |
| 日期格式 (`YYYY-MM-DD`) | `ENFORCE_ROW_VALIDATION` | `#checkedValue.matches('^\\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])$')` | `'SheetName : ' + #sheetName + ', ' + #excelAddress + ' 資料檢核有誤，日期格式須為 YYYY-MM-DD'` |
| 選填欄位（有值才驗 Email） | `""` | `#checkedValue.matches('^[\\w.-]+@[\\w.-]+\\.[a-zA-Z]{2,}$')` | `'SheetName : ' + #sheetName + ', ' + #excelAddress + ' Email 格式不正確'` |

### 5.2 白名單與整表唯一性檢核 (`SHEET`)

```sql
-- 1. 宣告白名單變數 (須設定較小的 priority_no 確保先執行)
INSERT INTO validation_policy
(type, template_name, template_sheet_name, mapping_field_name, rule, expression, error_message, priority_no, active_flag)
VALUES
('SHEET', 'PO_IMPORT', 'PO_ITEM', 'validCurrencies', 'VARIABLE', '{''TWD'',''USD'',''EUR'',''JPY''}', '', 1, 'Y');

-- 2. 使用白名單檢查整張工作表之幣別欄位
INSERT INTO validation_policy
(type, template_name, template_sheet_name, mapping_field_name, rule, expression, error_message, priority_no, active_flag)
VALUES
('SHEET', 'PO_IMPORT', 'PO_ITEM', 'currency', '', '#contains(#validCurrencies, #sheet, ''currency'')', '', 2, 'Y');

-- 3. 檢查整張工作表之料號不可重複
INSERT INTO validation_policy
(type, template_name, template_sheet_name, mapping_field_name, rule, expression, error_message, priority_no, active_flag)
VALUES
('SHEET', 'PO_IMPORT', 'PO_ITEM', 'itemNo', '', '#validateDuplicate(#sheet, ''itemNo'')', '', 3, 'Y');
```

### 5.3 跨工作表主明細外鍵關聯

```sql
-- 步驟 A：於主表 (PO_HEADER) 抽取所有單號為集合變數 #headerPoNos
('SHEET', 'PO_IMPORT', 'PO_HEADER', 'headerPoNos', 'VARIABLE', '#toSet(#sheet, ''poNo'')', '', 1, 'Y')

-- 步驟 B：於明細表 (PO_ITEM) 驗證每一列的 poNo 必存在於 #headerPoNos
('ROW', 'PO_IMPORT', 'PO_ITEM', 'poNo', 'ENFORCE_ROW_VALIDATION', '#headerPoNos.contains(#checkedValue)', '''SheetName : '' + #sheetName + '', '' + #excelAddress + '' 查無對應主檔採購單號''', 2, 'Y')
```

---

## 六、 已知邊界條件與設計注意事項

為確保實務運作穩定，開發與維運人員應留意以下引擎現行特性（亦為後續演進優化項目）：

1. **規則排序與啟用過濾**：目前 `ValidationPolicyRepository.findByTemplateName(templateName)` 尚未在查詢方法顯式加上 `AndActiveFlagOrderByPriorityNoAsc`；因此 `VARIABLE` 規則目前依賴資料庫寫入順序或 ID 順序排在引用它的規則之前。建議後續優化為 `findByTemplateNameAndActiveFlagOrderByPriorityNoAsc(String templateName, YesNo activeFlag)`。
2. **SpEL 安全性邊界**：`CustomValidator` 使用 `StandardEvaluationContext`（支援 `T(...)` 呼叫靜態類別如 `T(Double).parseDouble(...)`），因此 `validation_policy` 資料表屬於**受信任的管理員配置資料**，嚴禁直接將未經授權的外部使用者輸入拼接為 SpEL 表達式。
3. **空工作表處理**：若工作表完全無資料列（僅標題列），`TemplateHeaderNormalizer` 會視 `rawRowList` 為空集合，若該表配置了 `isRequired = Y` 的欄位，會觸發 `REQUIRED_HEADER_MISSING` 防呆錯誤。
4. **跨表順序依賴**：`ExcelUtil.readAllSheets` 使用 `LinkedHashMap` 保持工作簿原始頁籤順序；使用跨工作表 `VARIABLE` 時，產出變數的主工作表必須排在消費變數的明細工作表之前。

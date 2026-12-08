# 系統整合、新增範本 SOP 與架構擴充藍圖 (Integration & Extension Guide)

> **文件版本**：v1.0.0  
> **建立日期**：2026-12-09  
> **適用對象**：後端開發工程師、系統整合架構師、維運人員

---

## 一、 新增業務 Excel 範本標準作業程序 (New Template SOP)

當企業需要導入全新的 Excel 匯入業務（例如 `EXPENSE_IMPORT` 費用報銷單）時，可依照以下四個步驟完成零侵入擴充：

### 步驟 1：定義資料庫三層配置（零程式碼部署）

1. **Level 1 工作表對映 (`template_sheet_mapping`)**：可透過 `POST /api/v1/template-sheet-mappings` 或 SQL 建立。
   ```sql
   INSERT INTO template_sheet_mapping (template_name, sheet_code, display_name, sheet_index, is_required, active_flag)
   VALUES ('EXPENSE_IMPORT', 'EXPENSE_ITEM', '費用報銷明細', 0, 'Y', 'Y');
   ```
2. **Level 2 欄位對映 (`template_field_mapping`)**：可透過 `POST /api/v1/template-field-mappings` 或 SQL 建立。
   ```sql
   INSERT INTO template_field_mapping
   (template_name, template_sheet_name, field_code, display_name, column_index, is_required, data_type, active_flag)
   VALUES
   ('EXPENSE_IMPORT', 'EXPENSE_ITEM', 'receiptNo', '憑證號碼', 1, 'Y', 'STRING', 'Y'),
   ('EXPENSE_IMPORT', 'EXPENSE_ITEM', 'amount',    '報銷金額', 2, 'Y', 'NUMBER', 'Y');
   ```
3. **驗證策略規則 (`validation_policy`)**：撰寫 `ROW` / `SHEET` / `VARIABLE` SpEL 規則（詳見 [SPEL_VALIDATION_ENGINE_DESIGN.md](../architecture/SPEL_VALIDATION_ENGINE_DESIGN.md)）。
   ```sql
   INSERT INTO validation_policy
   (type, template_name, template_sheet_name, mapping_field_name, rule, expression, error_message, priority_no, active_flag)
   VALUES
   ('SHEET', 'EXPENSE_IMPORT', 'EXPENSE_ITEM', 'receiptNo', '', '#validateDuplicate(#sheet, ''receiptNo'')', '', 1, 'Y'),
   ('ROW',   'EXPENSE_IMPORT', 'EXPENSE_ITEM', 'amount', 'ENFORCE_ROW_VALIDATION',
    '#isNumeric(#checkedValue) && T(Double).parseDouble(#checkedValue) > 0',
    '''SheetName : '' + #sheetName + '', '' + #excelAddress + '' 報銷金額必須大於 0''', 2, 'Y');
   ```

---

### 步驟 2：選擇接入管道

#### 管道 A：直接沿用通用 REST 上傳端點

無需新增任何 Controller，前端直接呼叫既有的 `POST /api/v1/upload`（`multipart/form-data`），於 `resource` Part 指定 `"name": "EXPENSE_IMPORT"` 即可自動觸發檢核：

```bash
curl -X POST http://localhost:8080/api/v1/upload \
  -F 'resource={"name":"EXPENSE_IMPORT","type":"EXPENSE","fileType":"xlsx","fileName":"202612_expense.xlsx"};type=application/json' \
  -F 'file=@./202612_expense.xlsx'
```

#### 管道 B：實作專屬批次/物件儲存處理器 (`BatchFileProcessor`)

若檔案來自排程掃描、SFTP、MinIO 或 AWS S3，在 `com.example.demo.iface.schedule.processor` 下實作 [BatchFileProcessor](../../src/main/java/com/example/demo/iface/schedule/processor/BatchFileProcessor.java)：

```java
@Slf4j
@Component("expenseImportFileProcessor")
@RequiredArgsConstructor
public class ExpenseImportFileProcessor implements BatchFileProcessor {

    private static final String TEMPLATE_NAME = "EXPENSE_IMPORT";
    private final UploadCommandService uploadCommandService;

    @Override
    public String getTemplateName() {
        return TEMPLATE_NAME;
    }

    @Override
    @CustomValidate(templateName = TEMPLATE_NAME)
    public void processStream(InputStream inputStream) throws IOException {
        UploadTemplateCommand command = new UploadTemplateCommand(
                TEMPLATE_NAME, "EXPENSE", "xlsx", null, "STREAM_EXPENSE_IMPORT.xlsx"
        );
        uploadCommandService.upload(command, inputStream);
    }

    @Override
    @CustomValidate(templateName = TEMPLATE_NAME)
    public void processFile(File excelFile) throws IOException {
        try (FileInputStream fis = new FileInputStream(excelFile)) {
            processStream(fis);
        }
    }
}
```

> **重要提醒**：`processFile` 與 `processStream` 在介面層已宣告 `@CustomValidate(templateName = "#this.templateName")`，也可於實作類別方法覆寫靜態名稱。透過 Spring Proxy 呼叫時，`CustomValidationAspect` 會先完成檢核並重設 `InputStream`，**切勿在類別內部直接以 `this.processStream(...)` 自呼叫**，否則會繞過 Spring AOP 代理（可改為透過注入代理或拆出共用 private 方法，或像 [PoImportFileProcessor](../../src/main/java/com/example/demo/iface/schedule/processor/PoImportFileProcessor.java) 一樣各自組裝 `UploadTemplateCommand` 直接呼叫 `uploadCommandService.upload(...)`）。

---

### 步驟 3：接入下游業務入庫邏輯

目前 [UploadCommandService.java](../../src/main/java/com/example/demo/application/service/UploadCommandService.java) 的 `upload(UploadTemplateCommand command, InputStream fileStream)` 僅作為驗證通過後的業務接點。實際導入至業務系統時，建議依循六角形架構擴充：

1. 定義下游 Outbound Port（例如 `ExpenseImportPersistencePort` 或 `ImportEventPublisherPort`）。
2. 在基礎設施層利用已正規化的工作表資料（或搭配 `BaseDataTransformer` / 專屬 Assembler）轉換為業務領域模型或批次寫入資料表。
3. 保持 `UploadCommandService` 的 `@Transactional` 邊界完整，確保單筆入庫異常時整批回滾。

---

### 步驟 4：撰寫 BDD Gherkin 驗收測試

依 [AGENTS.md](../../.agents/AGENTS.md) 規範，新增範本至少需補齊下列測試情境並以 Gherkin Javadoc 描述：

1. **正向流程**：中文工作表與中文標題皆齊全且資料合規 -> 驗證通過，成功呼叫下游服務。
2. **Level 1 缺工作表**：缺少必要工作表 -> 拋出 `ExcelValidationException`（`REQUIRED_SHEET_MISSING`）。
3. **Level 2 缺標題**：工作表存在但缺少必備中文標題 -> 拋出 `ExcelValidationException`（`REQUIRED_HEADER_MISSING`）。
4. **SpEL 業務違規**：空值、格式錯誤、重複料號、不在白名單 -> 驗證回傳精準 Excel 座標（如 `B2`、`C4`）與友善工作表名稱。

---

## 二、 技術架構演進與擴充藍圖 (Extension Roadmap)

基於目前程式碼盤點，以下列出四項高價值的架構演進方向與建議設計方案：

### 2.1 `ValidationPolicy` 查詢強化與線上 CRUD 管理

- **現況**：`template_sheet_mapping` 與 `template_field_mapping` 已具備完整六角形分層 CRUD API；`validation_policy` 目前僅透過 SQL 維護，且 `ValidationPolicyRepository.findByTemplateName(templateName)` 尚未過濾 `activeFlag = Y` 或排序 `priorityNo`。
- **演進設計**：
  1. 在 `ValidationPolicyRepository` 新增 `findByTemplateNameAndActiveFlagOrderByPriorityNoAsc(String templateName, YesNo activeFlag)` 並切換 `ExcelValidatorAdapter` 呼叫。
  2. 仿照 `TemplateFieldMapping` 套件模式，補齊 `ValidationPolicyUseCase`、`ValidationPolicyApplicationService`、`ValidationPolicyController`（`/api/v1/validation-policies`）。
  3. 新增寫入前的 **SpEL 語法靜態預檢（Dry-Run Parse）**：於 Create/Update 時呼叫 `SpelExpressionParser.parseExpression(...)` 驗證語法正確性，避免寫入無效表達式影響線上檢核。

### 2.2 Redis 規則與雙層對映快取層設計

- **現況**：[pom.xml](../../pom.xml) 已引入 `spring-boot-starter-data-redis`，但每次 Excel 驗證仍直接對資料庫發起 3 次查詢（Policy、SheetMapping、FieldMapping）。
- **演進設計**（Cache-Aside 模式）：

```mermaid
flowchart LR
    Adapter["ExcelValidatorAdapter"] --> Cache{"Redis Cache\ncv:policy:{template}\ncv:sheet:{template}\ncv:field:{template}"}
    Cache -->|Hit| Return["立即回傳設定清單"]
    Cache -->|Miss| DB[("MySQL DB")]
    DB --> WriteCache["回寫 Redis (TTL 30m)"] --> Return

    CRUD["Mapping / Policy\nCreate / Update / Delete"] -->|Evict| Cache
```

  - **Key 命名規範**：`cv:sheet:{templateName}`、`cv:field:{templateName}`、`cv:policy:{templateName}`。
  - **快取失效策略**：在 `TemplateSheetMappingApplicationService`、`TemplateFieldMappingApplicationService`（及未來的 Policy Service）的 `create / update / delete` 成功提交後主動 Evict 對應 `templateName` 的快取，同時保留 TTL（如 30 分鐘）作為最終一致性兜底。

### 2.3 `ExcelUtil` 解析能力強化

- **日期儲存格相容**：於 `ExcelUtil.parseCellValue` 的 `NUMERIC` 分支加入 `DateUtil.isCellDateFormatted(cell)`，自動格式化為標準 `yyyy-MM-dd`，消除使用者將 Excel 日期設為原生日期型別時正則失敗的問題。
- **公式儲存格支援**：處理 `CellType.FORMULA`，透過 `FormulaEvaluator` 讀取計算後的結果值，避免含公式的金額小計欄被讀成空字串。
- **大型檔案串流解析**：針對超過數萬列之巨量報表，可考慮在 `ExcelUtil` 新增基於 Apache POI `SXSSF` / `EventModel (XSSFReader + SAX)` 的低記憶體讀取實作。

### 2.4 文件與實作一致性維護

- [README.md](../../README.md) 第六節原展示之 Controller 路徑為 `/api/v1/templates/upload` 與 `#resource.type`，與實際 [UploadController.java](../../src/main/java/com/example/demo/iface/rest/UploadController.java)（`POST /api/v1/upload`、`#resource.name`）略有出入，團隊維護文件時應以 `UploadController` 與 OpenAPI `/v3/api-docs` 為單一事實來源（Single Source of Truth）。

# 系統總體架構設計書 (System Architecture Design)

> **文件版本**：v1.0.0  
> **建立日期**：2026-12-09  
> **適用專案**：`customized-validation-module`（Java 17 / Spring Boot 3.4.2）  
> **架構基準**：[AGENTS.md](../../.agents/AGENTS.md)（Clean Architecture / Hexagonal Architecture / Anti-Corruption Layer）

---

## 一、 系統定位與設計目標

`customized-validation-module` 是一個**通用型 Excel 宣告式資料驗證與防腐中介模組**。其核心目標在於將「多變的外部 Excel 格式」與「高頻異動的商業檢核規則」自業務服務中完全解耦：

1. **零業務領域侵入**：本模組定位為跨系統復用的驗證組件，不承載特定業務領域聚合根；規則與對映定義統一收斂於基礎設施持久化層（`infra.persistence`）。
2. **六角形架構邊界守護**：應用層（`application`）的所有 Port 僅接收純 Java 串流（`InputStream`）與不可變 `record`，完全隔絕 Spring Web `MultipartFile`、HTTP 物件與 JPA 實體。
3. **雙層防腐層（Two-Tier ACL）**：在資料進入驗證引擎前，依序完成「工作表名稱正規化（Level 1）」與「欄位標題正規化（Level 2）」，並落實兩階段快速失敗（Fail-Fast）。
4. **宣告式非侵入攔截**：透過 `@CustomValidate` AOP 切面，同時支援 Web REST 上傳、本機/SFTP 實體檔案與 MinIO/S3 物件儲存串流。
5. **資料庫驅動與 SpEL 動態運算**：驗證策略以資料表儲存並透過 Spring Expression Language（SpEL）動態求值，支援單列檢核、整表檢核與跨工作表關聯比對。

---

## 二、 六角形架構與分層設計

### 2.1 分層依賴關係圖

```mermaid
flowchart TB
    subgraph Config ["Configuration Layer (config)"]
        CFG["OpenApiConfig / WebConfig"]
    end

    subgraph Presentation ["Presentation Layer / Inbound Adapters (iface)"]
        REST["REST Controllers\nUploadController\nTemplateSheetMappingController\nTemplateFieldMappingController"]
        BATCH["Batch Adapters\nBatchFileProcessor\nPrImportFileProcessor / PoImportFileProcessor"]
        AOP["AOP Aspect\nCustomValidationAspect"]
        ADV["Exception Advice\nGlobalExceptionHandler"]
        ASM1["Resource Assemblers\niface.assembler"]
    end

    subgraph Application ["Application Layer (application)"]
        PORT_IN["Inbound Ports (UseCases)\nValidateExcelUseCase\nTemplateSheetMapping*UseCase\nTemplateFieldMapping*UseCase"]
        SVC["Application Services\nValidateExcelApplicationService\nUploadCommandService\nTemplateSheetMappingApplicationService\nTemplateFieldMappingApplicationService"]
        PORT_OUT["Outbound Ports\nExcelValidatorPort\nTemplateSheetMappingRepositoryPort\nTemplateFieldMappingRepositoryPort"]
        SHARED["Shared Records & Exceptions\nCommand / Query / Result / VO\nExcelValidationException / ValidationException"]
    end

    subgraph Infrastructure ["Infrastructure Layer / Outbound Adapters (infra)"]
        ADAPTER["Outbound Adapters\nExcelValidatorAdapter\nTemplateSheetMappingRepositoryAdapter\nTemplateFieldMappingRepositoryAdapter"]
        CV["Validation Core Engine (infra.cv)\nTemplateSheetNormalizer\nTemplateHeaderNormalizer\nCustomValidator / ExcelAddressParser"]
        UTIL["Infrastructure Utils (infra.util)\nExcelUtil / ValidationUtil / VariableUtil"]
        PERSIST["Persistence (infra.persistence)\nJPA Entities & Spring Data Repositories"]
    end

    DB[("MySQL / H2 Database")]

    REST --> AOP
    BATCH --> AOP
    REST --> ASM1
    REST --> PORT_IN
    REST --> SVC
    BATCH --> SVC
    AOP --> PORT_IN
    ADV -.-> SHARED

    PORT_IN --> SVC
    SVC --> PORT_OUT
    SVC --> SHARED

    ADAPTER -.->|implements| PORT_OUT
    ADAPTER --> CV
    ADAPTER --> UTIL
    ADAPTER --> PERSIST
    CV --> UTIL
    PERSIST --> DB
```

### 2.2 各層套件與職責對照

| 分層 | 套件路徑 | 核心職責 | 依賴約束 |
| :--- | :--- | :--- | :--- |
| **配置層** | `com.example.demo.config` | 集中管理 SpringDoc OpenAPI 3.0 與 WebMvc 等技術配置 | 可依賴所有層，嚴禁其他層反向依賴 |
| **表現層 (Inbound)** | `com.example.demo.iface` | REST API 控制器、批次檔案處理器、AOP 驗證切面、全域例外轉譯、Resource 與 Assembler | 僅依賴 `application`，不可直接呼叫 `infra` |
| **應用層 (Core)** | `com.example.demo.application` | UseCase 介面（`port.in`）、輸出埠合約（`port.out`）、應用服務編排、不可變 Command/Query/DTO/VO、例外定義、`@CustomValidate` 註解 | 純 Java 介面與資料載體，嚴禁 `MultipartFile`、HTTP 與 JPA 實體進入 Port |
| **基礎設施層 (Outbound)** | `com.example.demo.infra` | 實作 `port.out` 適配器、Apache POI 解析、雙層防腐正規化器、SpEL 驗證引擎、JPA Entity 與 Repository | 實作 `application.port.out`，隔離外部技術細節 |

### 2.3 物件命名規範落實

本專案所有資料載體嚴格遵循 [AGENTS.md](../../.agents/AGENTS.md) 規範，並以 Java 17 `record` 實作不可變純資料載體（禁止內嵌轉換邏輯，統一交由 `Assembler` 處理）：

- **Request Resource (`V + N + Resource`)**：`UploadTemplateResource`、`CreateTemplateSheetMappingResource`、`UpdateTemplateFieldMappingResource` 等。
- **Response Resource (`N + Ved + Resource`)**：`TemplateUploadedResource`、`TemplateSheetMappingCreatedResource`、`TemplateFieldMappingSearchedResource` 等。
- **Command (`V + N + Command`)**：`UploadTemplateCommand`、`CreateTemplateSheetMappingCommand`、`DeleteTemplateFieldMappingCommand` 等。
- **Query (`V + N + Query`)**：`GetTemplateSheetMappingQuery`、`SearchTemplateFieldMappingQuery` 等。
- **DTO (`N + Gotten/Searched + Result`)**：`TemplateSheetMappingGottenResult`、`TemplateFieldMappingSearchedResult` 等。
- **Port & Adapter**：Inbound Port 以 `UseCase` 結尾，Outbound Port 以 `Port` 結尾，Outbound Adapter 以 `Adapter` 結尾。

---

## 三、 宣告式 AOP 驗證切面機制 (`@CustomValidate`)

### 3.1 註解定義

[CustomValidate.java](../../src/main/java/com/example/demo/application/annotation/CustomValidate.java) 可標註於方法或類別（`@Target({ElementType.METHOD, ElementType.TYPE})`），支援三個屬性：

| 屬性 | 預設值 | 說明 |
| :--- | :--- | :--- |
| `templateName` / `value` | `""` | 範本唯一代碼。以 `#` 開頭時走 SpEL 動態解析（如 `#resource.name`、`#this.templateName`）；否則視為靜態常數（如 `"PO_IMPORT"`）。留空時自動反射探測入參的 `name()` 或 `getTemplateName()`。 |
| `file` | `""` | 指定檔案來源參數名稱或 SpEL 表達式。留空時自動掃描方法入參中第一個符合支援型別的參數。 |

### 3.2 切面執行生命週期 (`CustomValidationAspect`)

[CustomValidationAspect.java](../../src/main/java/com/example/demo/iface/aspect/CustomValidationAspect.java) 採 `@Around` 環繞通知，確保在目標業務方法執行前完成 **Fail-Fast** 檢核：

```mermaid
sequenceDiagram
    autonumber
    participant Caller as 呼叫端 (HTTP / 排程)
    participant Aspect as CustomValidationAspect
    participant UseCase as ValidateExcelUseCase
    participant Adapter as ExcelValidatorAdapter
    participant Target as 目標方法 (Controller / Processor)

    Caller->>Aspect: 呼叫標註 @CustomValidate 的方法
    Aspect->>Aspect: 依序尋找註解 (具體方法 -> 介面方法 -> 類別)
    Aspect->>Aspect: 建立 SpEL Context (注入 #this, #target 與參數名)
    Aspect->>Aspect: 解析 templateName (SpEL / 常數 / 反射自動探測)
    Aspect->>Aspect: 解析檔案來源 (MultipartFile / InputStream / File / byte[] / Resource)
    alt 檔案為空或不存在
        Aspect-->>Caller: 拋出 ValidationException (PARAM_INVALID -> HTTP 400)
    end
    alt 檔案來源為 InputStream
        Aspect->>Aspect: readAllBytes() 緩存至記憶體 byte[]
        Aspect->>UseCase: validateExcel(templateName, new ByteArrayInputStream(bytes))
        UseCase->>Adapter: validateExcelData(templateName, stream)
        Aspect->>Aspect: 將 args[i] 替換為全新 ByteArrayInputStream(bytes)
    else 其他來源 (MultipartFile / File / byte[] / Resource)
        Aspect->>UseCase: validateExcel(templateName, inputStream)
        UseCase->>Adapter: validateExcelData(templateName, stream)
    end
    alt 驗證失敗
        Adapter-->>Caller: 拋出 ExcelValidationException (HTTP 422)
    else 驗證通過
        Aspect->>Target: joinPoint.proceed(args)
        Target-->>Caller: 執行下游業務處理並回傳結果
    end
```

> **關鍵設計：串流耗損防護（Stream Reset Protection）**  
> Java 的 `InputStream`（特別是 MinIO / AWS S3 回傳的網路串流）具備「讀取一次即耗盡」的特性。切面在驗證 `InputStream` 時先讀入 `byte[]`，以獨立的 `ByteArrayInputStream` 送交驗證，驗證通過後再將原呼叫參數陣列 `args[i]` 替換成全新的 `ByteArrayInputStream`，確保下游 `UploadCommandService` 能從頭完整讀取。

---

## 四、 多端輸入適配設計（REST API 與雲原生串流批次）

### 4.1 Web REST 入口 (`UploadController`)

- 端點：`POST /api/v1/upload`（`multipart/form-data`）
- 同時接收 JSON 中繼資訊（`@RequestPart("resource") @Valid UploadTemplateResource`）與二進位檔案（`@RequestPart("file") MultipartFile`）。
- 標註 `@CustomValidate(templateName = "#resource.name")`，由切面自動攔截檢核，通過後由 `UploadResourceAssembler` 轉為 `UploadTemplateCommand` 並交由 `UploadCommandService` 處理。

### 4.2 雲原生批次處理介面 (`BatchFileProcessor`)

[BatchFileProcessor.java](../../src/main/java/com/example/demo/iface/schedule/processor/BatchFileProcessor.java) 抽離了特定排程器框架與本機磁碟假設，介面層預設宣告 `@CustomValidate(templateName = "#this.templateName")`：

- `processStream(InputStream inputStream)`：直接承接 MinIO / S3 / SFTP 串流，**無需本機磁碟暫存檔**，符合容器化無狀態部署要求。
- `processFile(File excelFile)`：支援傳統本機或掛載目錄檔案。
- `supports(File file)`：提供處理器自動路由判斷（例如 `PoImportFileProcessor` 預設匹配 `PO*.xlsx` / `PO*.xls`）。

---

## 五、 資料庫實體關聯模型 (ER Diagram & Schema)

系統檢核引擎由三張核心資料表驅動，初始化腳本位於 [sql/init-schema.sql](../../sql/init-schema.sql)、[sql/pr-import-init.sql](../../sql/pr-import-init.sql) 與 [sql/po-import-init.sql](../../sql/po-import-init.sql)。

```mermaid
erDiagram
    TEMPLATE_SHEET_MAPPING {
        bigint id PK "主鍵流水號"
        varchar template_name UK "範本唯一名稱 (如 PR_IMPORT)"
        varchar sheet_code UK "內部統一工作表代碼 (如 PR_ITEM)"
        varchar display_name "Excel 實體頁籤名稱 (如 請購明細清單)"
        int sheet_index "預期工作表索引 (0-based, 可空)"
        char is_required "是否必備工作表 (Y/N)"
        char active_flag "啟用註記 (Y/N)"
        datetime created_time "建立時間"
        datetime updated_time "更新時間"
    }

    TEMPLATE_FIELD_MAPPING {
        bigint id PK "主鍵流水號"
        varchar template_name UK "範本唯一名稱"
        varchar template_sheet_name UK "所屬工作表代碼 (對應 sheet_code)"
        varchar field_code UK "內部統一屬性代碼 (如 itemNo)"
        varchar display_name "Excel 實體標題名稱 (如 物料料號)"
        int column_index "預期欄位順序 (1-based, 可空)"
        char is_required "是否必備欄位標題 (Y/N)"
        varchar data_type "資料型別 (STRING/NUMBER/DATE)"
        char active_flag "啟用註記 (Y/N)"
        datetime created_time "建立時間"
        datetime updated_time "更新時間"
    }

    VALIDATION_POLICY {
        bigint id PK "主鍵流水號"
        varchar type "規則類型 (ROW / SHEET)"
        varchar template_name "範本唯一名稱"
        varchar template_sheet_name "目標工作表代碼 (對應 sheet_code)"
        varchar mapping_field_name "目標欄位代碼或變數名稱"
        varchar rule "規則代碼 (ENFORCE_ROW_VALIDATION / VARIABLE / 空)"
        text expression "SpEL 檢核或變數計算表達式"
        text error_message "SpEL 錯誤訊息模板"
        int priority_no "規則執行優先序"
        char active_flag "啟用註記 (Y/N)"
    }

    TEMPLATE_SHEET_MAPPING ||--o{ TEMPLATE_FIELD_MAPPING : "template_name + sheet_code"
    TEMPLATE_SHEET_MAPPING ||--o{ VALIDATION_POLICY : "template_name + sheet_code"
```

### 索引與唯一鍵設計

| 資料表 | 唯一鍵 / 索引 | 用途說明 |
| :--- | :--- | :--- |
| `template_sheet_mapping` | `uq_template_sheet (template_name, sheet_code)`<br>`idx_sheet_template (template_name)`<br>`idx_sheet_display (template_name, display_name)` | 保證同一範本下工作表代碼不重複，加速依範本載入與顯示名稱查詢 |
| `template_field_mapping` | `uq_template_sheet_field (template_name, template_sheet_name, field_code)`<br>`idx_template_sheet (template_name, template_sheet_name)`<br>`idx_template_sheet_display (template_name, template_sheet_name, display_name)` | 保證同範本同工作表下欄位代碼唯一，加速正規化字典建構 |
| `validation_policy` | `idx_policy_template (template_name)` | 加速依 `template_name` 載入全套驗證規則 |

---

## 六、 REST API 完整規格清單

系統整合 SpringDoc OpenAPI 3.0，啟動後可於 `/swagger-ui.html` 檢視互動式規格。

### 6.1 範本上傳檢核 API (`/api/v1/upload`)

| 方法 | 路徑 | Content-Type | 說明 | 成功狀態碼 |
| :--- | :--- | :--- | :--- | :---: |
| `POST` | `/api/v1/upload` | `multipart/form-data` | 上傳 `resource`（JSON：`UploadTemplateResource`）與 `file`（`.xlsx`），自動執行 `@CustomValidate` 檢核並進入上傳服務 | `200 OK` |

### 6.2 Level 1 工作表對映維護 API (`/api/v1/template-sheet-mappings`)

| 方法 | 路徑 | 請求參數 / Body | 說明 | 成功狀態碼 |
| :--- | :--- | :--- | :--- | :---: |
| `POST` | `/api/v1/template-sheet-mappings` | `CreateTemplateSheetMappingResource` | 新增工作表對映（預設 `isRequired=Y`, `activeFlag=Y`） | `201 Created` |
| `PUT` | `/api/v1/template-sheet-mappings/{id}` | Path `id (>0)` + `UpdateTemplateSheetMappingResource` | 更新指定工作表對映 | `200 OK` |
| `DELETE` | `/api/v1/template-sheet-mappings/{id}` | Path `id (>0)` | 刪除指定工作表對映 | `200 OK` |
| `GET` | `/api/v1/template-sheet-mappings/{id}` | Path `id (>0)` | 依主鍵查詢單筆工作表對映 | `200 OK` |
| `GET` | `/api/v1/template-sheet-mappings` | Query `templateName`, `sheetCode`, `displayName`, `activeFlag`（皆選填） | 多條件動態搜尋工作表對映清單 | `200 OK` |

### 6.3 Level 2 欄位對映維護 API (`/api/v1/template-field-mappings`)

| 方法 | 路徑 | 請求參數 / Body | 說明 | 成功狀態碼 |
| :--- | :--- | :--- | :--- | :---: |
| `POST` | `/api/v1/template-field-mappings` | `CreateTemplateFieldMappingResource` | 新增欄位標題對映（預設 `isRequired=N`, `dataType="STRING"`, `activeFlag=Y`） | `201 Created` |
| `PUT` | `/api/v1/template-field-mappings/{id}` | Path `id (>0)` + `UpdateTemplateFieldMappingResource` | 更新指定欄位對映 | `200 OK` |
| `DELETE` | `/api/v1/template-field-mappings/{id}` | Path `id (>0)` | 刪除指定欄位對映 | `200 OK` |
| `GET` | `/api/v1/template-field-mappings/{id}` | Path `id (>0)` | 依主鍵查詢單筆欄位對映 | `200 OK` |
| `GET` | `/api/v1/template-field-mappings` | Query `templateName`, `templateSheetName`, `fieldCode`, `displayName`, `activeFlag`（皆選填） | 多條件動態搜尋欄位對映清單 | `200 OK` |

---

## 七、 例外處理與錯誤回應契約

所有應用層與表現層例外均由 [GlobalExceptionHandler.java](../../src/main/java/com/example/demo/iface/advice/GlobalExceptionHandler.java) 統一攔截並轉換為標準 JSON 格式：

| 例外類型 | HTTP 狀態碼 | 回應結構 | 錯誤代碼 (`code`) | 觸發情境 |
| :--- | :---: | :--- | :--- | :--- |
| `ExcelValidationException` | `422 Unprocessable Entity` | `BaseExceptionsResponse` (`code`, `messages[]`) | `"VALIDATE_FAILED"` | 缺少必備工作表、缺少必備標題、或 SpEL 業務資料檢核失敗 |
| `ValidationException` (`NOT_FOUND`) | `404 Not Found` | `BaseExceptionResponse` (`code`, `message`) | `"NOT_FOUND"` | 查無指定 ID 之工作表/欄位對映資源 |
| `ValidationException` (其他) | `400 Bad Request` | `BaseExceptionResponse` (`code`, `message`) | 例外自帶 `code`（如 `"PARAM_INVALID"`、`"DUPLICATE_MAPPING"`） | 空檔案、唯一鍵重複、商業參數違規 |
| `MethodArgumentNotValidException` / `HandlerMethodValidationException` / `ConstraintViolationException` | `400 Bad Request` | `BaseExceptionsResponse` (`code`, `messages[]`) | `"PARAM_VALIDATION_FAILED"` | Bean Validation (`@Valid` / `@Positive` / `@NotBlank`) 檢核失敗 |
| `IllegalArgumentException` | `400 Bad Request` | `BaseExceptionResponse` (`code`, `message`) | `"PARAM_INVALID"` | 註解無法解析 `templateName` 或找不到檔案來源參數 |

### 標準錯誤回應範例 (HTTP 422)

```json
{
  "code": "VALIDATE_FAILED",
  "messages": [
    "SheetName : 採購訂單明細, G3 資料檢核發生錯誤，採購單價必須為大於 0 之數值",
    "SheetName : 採購訂單明細, D4 資料檢核發生錯誤，欄位 itemNo 的值 'MAT-001' 重複"
  ]
}
```

---

## 八、 系統組態與非功能性設計

依據 [application.properties](../../src/main/resources/application.properties)：

| 配置項目 | 預設值 | 設計考量 |
| :--- | :--- | :--- |
| `spring.servlet.multipart.max-file-size` | `10MB` | 單檔上傳上限，防範過大 Excel 耗盡記憶體 |
| `spring.servlet.multipart.max-request-size` | `20MB` | 單次請求總大小上限 |
| `spring.jpa.open-in-view` | `false` | 關閉 OSIV，避免 DB 連線在 View 階段長期佔用 |
| `spring.jpa.hibernate.ddl-auto` | `none` | 生產環境禁止自動異動 Schema，改由 `sql/` 腳本受控初始化 |
| `spring.datasource.hikari.maximum-pool-size` | `20` | 連線池上限配置，確保併發檢核查詢穩定 |
| 編譯參數 (`maven-compiler-plugin`) | `-parameters` | 保留方法參數名稱至 bytecode，供 `CustomValidationAspect` 的 `DefaultParameterNameDiscoverer` 解析 `#resource` 等 SpEL 參數名 |

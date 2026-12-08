# Excel 範本客製驗證 (Customized Validation Module)

[![Java 17](https://img.shields.io/badge/Java-17-orange.svg)](https://www.oracle.com/java/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.4.2-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![Clean Architecture](https://img.shields.io/badge/Architecture-Clean%20%2F%20Hexagonal-blue.svg)](./doc/architecture/SYSTEM_ARCHITECTURE_DESIGN.md)
[![OpenAPI](https://img.shields.io/badge/OpenAPI-3.0%20(SpringDoc)-green.svg)](http://localhost:8080/swagger-ui.html)
[![Build Status](https://img.shields.io/badge/Build-Passing%20(81%2F81%20Tests)-success.svg)](#四快速開始-quick-start)

**Excel 範本客製驗證**（`customized-validation-module`）是一個基於 Spring Boot 3 與六角形架構的**宣告式 Excel 範本資料驗證與雙層防腐模組**。  
它將「**外部多變的 Excel 範本結構（中文工作表頁籤與欄位標題）**」與「**高頻異動的客製檢核規則**」全面外移至資料庫與 SpEL 規則引擎，讓業務端只需透過單一 `@CustomValidate` 註解，即可零侵入防護 **Web REST 上傳**與 **MinIO / S3 / 本機批次串流**。

> **快速導覽**：[核心能力](#一核心能力一覽) · [架構與資料流](#二架構與資料流設計) · [適用場景](#三典型應用場景) · [快速開始](#四快速開始-quick-start) · [接入範例](#五最小接入範例) · [完整文件中心](./doc/README.md)

---

## 一、核心能力一覽

| 核心特色 | 解決的痛點 | 關鍵元件 | 深入文件 |
| :--- | :--- | :--- | :--- |
| **宣告式 AOP 檢核 (`@CustomValidate`)** | 消除控制器與批次服務重複的檔案校驗樣板，並自動保護 `InputStream` 不因讀取驗證而耗盡 | [CustomValidate](./src/main/java/com/example/demo/application/annotation/CustomValidate.java)、[CustomValidationAspect](./src/main/java/com/example/demo/iface/aspect/CustomValidationAspect.java) | [系統總體架構設計書](./doc/architecture/SYSTEM_ARCHITECTURE_DESIGN.md) |
| **雙層範本防腐對映 (Two-Tier ACL)** | 外部中文頁籤/標題與內部代碼解耦，兩階段前置防呆（缺工作表 / 缺標題立即 Fail-Fast） | [TemplateSheetNormalizer](./src/main/java/com/example/demo/infra/cv/normalizer/TemplateSheetNormalizer.java)、[TemplateHeaderNormalizer](./src/main/java/com/example/demo/infra/cv/normalizer/TemplateHeaderNormalizer.java) | [雙層範本對映規格書](./doc/architecture/TEMPLATE_FIELD_MAPPING_DESIGN.md) |
| **SpEL 動態驗證核心引擎** | 規則存於資料庫，支援單列必填/格式、整表防重複、白名單與跨工作表主明細外鍵比對，並精準報錯至 Excel 座標（如 `G3`） | [CustomValidator](./src/main/java/com/example/demo/infra/cv/validator/CustomValidator.java)、[ValidationUtil](./src/main/java/com/example/demo/infra/util/ValidationUtil.java)、[VariableUtil](./src/main/java/com/example/demo/infra/util/VariableUtil.java) | [SpEL 驗證引擎設計書](./doc/architecture/SPEL_VALIDATION_ENGINE_DESIGN.md) |
| **多端輸入適配（REST + 串流批次）** | 同時支援 Swagger/Web 上傳與雲原生 MinIO/S3 零磁碟落地串流處理 | [UploadController](./src/main/java/com/example/demo/iface/rest/UploadController.java)、[BatchFileProcessor](./src/main/java/com/example/demo/iface/schedule/processor/BatchFileProcessor.java) | [整合與新增範本 SOP](./doc/guides/INTEGRATION_AND_EXTENSION_GUIDE.md) |
| **資料庫元資料與線上 CRUD** | 透過三張鬆耦合實體驅動規則，並提供工作表與欄位對映 REST API 線上維護 | [TemplateSheetMapping](./src/main/java/com/example/demo/infra/persistence/entity/TemplateSheetMapping.java)、[TemplateFieldMapping](./src/main/java/com/example/demo/infra/persistence/entity/TemplateFieldMapping.java)、[ValidationPolicy](./src/main/java/com/example/demo/infra/persistence/entity/ValidationPolicy.java) | [持久化實體設計規格書](./doc/architecture/ENTITY_INVENTORY.md) |

---

## 二、架構與資料流設計

本模組嚴格遵循 [AGENTS.md](./.agents/AGENTS.md) 的 **Clean Architecture / 六角形架構（Ports & Adapters）** 規範：應用層 Port 僅收純 Java `InputStream` 與不可變 `record`，零技術框架物件侵入。

### 端到端驗證資料流

```mermaid
flowchart LR
    IN["Web 上傳 (REST)\n或 MinIO/S3/File 批次"] --> AOP["@CustomValidate AOP\n解析範本名 + 保護串流"]
    AOP --> APP["Application Layer\nValidateExcelUseCase"]
    APP --> POI["ExcelUtil\n解析多工作表矩陣"]
    POI --> L1["Level 1 ACL\n工作表防呆與正規化"]
    L1 --> L2["Level 2 ACL\n欄位標題防呆與正規化"]
    L2 --> SPEL["CustomValidator\nSpEL ROW / SHEET / VARIABLE"]
    SPEL -->|違規| ERR["ExcelValidationException\n精準座標報錯 (HTTP 422)"]
    SPEL -->|通過| BIZ["下游業務服務\nUploadCommandService"]
```

### 六角形分層職責

| 分層 | 套件路徑 | 核心職責 |
| :--- | :--- | :--- |
| **配置層** | `com.example.demo.config` | 集中管理 SpringDoc OpenAPI 3.0 與 WebMvc 設定 |
| **表現層 (Inbound)** | `com.example.demo.iface` | REST API 控制器、批次檔案/串流處理器、AOP 驗證切面、全域例外轉譯、Resource 與 Assembler |
| **應用層 (Core)** | `com.example.demo.application` | UseCase（`port/in`）、輸出埠（`port/out`）、服務編排、`@CustomValidate`、例外契約與 `shared/` 不可變資料載體 |
| **基礎設施層 (Outbound)** | `com.example.demo.infra` | Outbound Adapters、雙層防腐正規化器、SpEL 核心引擎、POI 工具與 JPA 持久化實體/倉儲 |

> 完整分層依賴圖、序列圖、ER 圖與例外回應契約，請參閱 [系統總體架構設計書](./doc/architecture/SYSTEM_ARCHITECTURE_DESIGN.md)。

---

## 三、典型應用場景

| 場景 | 常見痛點 | 本模組落地價值 | 參考實作指南 |
| :--- | :--- | :--- | :--- |
| **供應鏈 / ERP 單據批次匯入** | 各廠區與供應商 Excel 頁籤與中文標題不一、母子表單號需跨表校驗、料號不可重複 | 雙層對映免改檔 + `#toSet` 跨表外鍵 + `#validateDuplicate` 雙向標記重複列 | [PR 匯入指南](./doc/guides/PR_IMPORT_IMPLEMENTATION_GUIDE.md) / [PO 匯入指南](./doc/guides/PO_IMPORT_IMPLEMENTATION_GUIDE.md) |
| **雲原生無狀態批次排程** | 容器 Pod 磁碟空間有限，從 MinIO / S3 下載暫存檔易造成 I/O 瓶頸 | `BatchFileProcessor.processStream(InputStream)` 純記憶體串流驗證與自動重設 | [整合與擴充指南](./doc/guides/INTEGRATION_AND_EXTENSION_GUIDE.md) |
| **多租戶 / 異質系統整合** | 新增合作夥伴格式就得改碼重啟服務 | 透過 Mapping CRUD API 線上新增別名與欄位對映，零停機生效 | [雙層對映規格書](./doc/architecture/TEMPLATE_FIELD_MAPPING_DESIGN.md) |
| **財務核銷與動態公式檢核** | 含千分位逗號數值、金額公式平衡與科目代碼白名單檢核 | 內建 `#isNumeric`、`#isNotNumericWithComma`、`#contains` 與 SpEL 公式運算 | [SpEL 引擎設計書](./doc/architecture/SPEL_VALIDATION_ENGINE_DESIGN.md) |
| **前後端分離防禦式入口** | 上傳錯誤 Excel 僅回傳不明 500 錯誤，使用者難以排查 | 統一轉譯為 HTTP `422` 結構化清單，精準定位至工作表中文名與儲存格（如 `B3`） | [系統總體架構設計書](./doc/architecture/SYSTEM_ARCHITECTURE_DESIGN.md) |

---

## 四、快速開始 (Quick Start)

### 環境需求
- **JDK**：Java 17+
- **Build Tool**：Maven 3.8+（專案內含 `mvnw` / `mvnw.cmd`）
- **Database**：MySQL 8.0+（本機測試自動使用 H2 In-Memory）

### 1. 資料庫初始化（選用，啟動實體 MySQL 時執行）
依序執行 `sql/` 目錄下腳本（詳見 [sql/README.md](./sql/README.md)）：
1. [sql/init-schema.sql](./sql/init-schema.sql)：建立三張核心表並匯入 `USER_PROFILE`、`DEPT_PROFILE` 種子資料。
2. [sql/pr-import-init.sql](./sql/pr-import-init.sql)：初始化請購單範本（`PR_IMPORT`）。
3. [sql/po-import-init.sql](./sql/po-import-init.sql)：初始化採購單範本（`PO_IMPORT`）。

### 2. 執行全套測試（BDD Gherkin，共 81 個案例）

```powershell
# Windows
.\mvnw.cmd clean test

# Linux / macOS
./mvnw clean test
```

### 3. 啟動應用程式與檢視 API 文件

```powershell
.\mvnw.cmd spring-boot:run
```

- **Swagger UI**：`http://localhost:8080/swagger-ui.html`
- **OpenAPI 3.0 JSON**：`http://localhost:8080/v3/api-docs`
- **Postman Collection**：[customized_validation-demo.postman_collection.json](./customized_validation-demo.postman_collection.json)

### 主要 REST API 速查

| 模組 | 端點 | 說明 |
| :--- | :--- | :--- |
| **範本上傳檢核** | `POST /api/v1/upload` | `multipart/form-data` 上傳 `resource`（JSON）與 `file`（`.xlsx`），自動執行雙層防腐與 SpEL 檢核 |
| **Level 1 工作表對映** | `GET / POST / PUT / DELETE /api/v1/template-sheet-mappings` | 線上維護工作表頁籤別名、必備旗標與條件查詢 |
| **Level 2 欄位對映** | `GET / POST / PUT / DELETE /api/v1/template-field-mappings` | 線上維護欄位標題別名、屬性代碼、資料型別與條件查詢 |

---

## 五、最小接入範例

### 1. REST Controller 宣告式檢核（實際實作見 [UploadController.java](./src/main/java/com/example/demo/iface/rest/UploadController.java)）

```java
@PostMapping(value = "", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
@CustomValidate(templateName = "#resource.name") // SpEL 動態取得範本代碼
public ResponseEntity<TemplateUploadedResource> upload(
        @RequestPart("resource") @Valid UploadTemplateResource resource,
        @RequestPart("file") MultipartFile file) throws IOException {

    UploadTemplateCommand command = uploadResourceAssembler.toCommand(resource);
    uploadCommandService.upload(command, file.getInputStream());
    return new ResponseEntity<>(new TemplateUploadedResource("200", "上傳成功"), HttpStatus.OK);
}
```

### 2. MinIO / S3 串流批次處理（實際實作見 [PoImportFileProcessor.java](./src/main/java/com/example/demo/iface/schedule/processor/PoImportFileProcessor.java)）

```java
@Override
@CustomValidate(templateName = "PO_IMPORT") // 切面自動檢核並重設 InputStream
public void processStream(InputStream inputStream) throws IOException {
    UploadTemplateCommand command = new UploadTemplateCommand(
            getTemplateName(), "PO", "xlsx", null, "STREAM_PO_IMPORT.xlsx"
    );
    uploadCommandService.upload(command, inputStream);
}
```

---

## 六、專案目錄結構

```text
customized-validation-module/
├── doc/                                     # 設計文件中心（架構 / 指南 / 重構紀錄）
│   ├── README.md                            #   文件總覽與閱讀路線
│   ├── architecture/                        #   系統架構、Entity 設計、雙層對映、SpEL 引擎
│   ├── guides/                              #   整合 SOP、PR/PO 業務實作指南
│   └── records/                             #   架構重構檢核清單
├── sql/                                     # DDL 與範本種子資料腳本
└── src/main/java/com/example/demo/
    ├── config/                              # 全域配置 (OpenApiConfig, WebConfig)
    ├── iface/                               # 表現層 (rest, schedule/processor, aspect, advice, resource, assembler)
    ├── application/                         # 應用核心層
    │   ├── annotation/                      #   @CustomValidate
    │   ├── exception/                       #   ExcelValidationException, ValidationException
    │   ├── port/                            #   in (UseCases) / out (Ports)
    │   ├── service/                         #   ApplicationService / CommandService
    │   └── shared/                          #   不可變資料合約 (command, query, dto, vo)
    └── infra/                               # 基礎設施層 (adapter, assembler, cv, persistence, util)
```

---

## 七、完整文件中心 (`doc/`)

建議從 [doc/README.md](./doc/README.md) 開始，或直接依需求跳轉至對應文件：

### 1. 系統架構與核心設計 (`doc/architecture/`)
- [SYSTEM_ARCHITECTURE_DESIGN.md](./doc/architecture/SYSTEM_ARCHITECTURE_DESIGN.md) — 系統總體架構、六角形分層、`@CustomValidate` AOP 時序、ER 圖、完整 API 與例外契約。
- [ENTITY_INVENTORY.md](./doc/architecture/ENTITY_INVENTORY.md) — 持久化實體設計規格書（建模定位、去關聯決策、代理鍵/自然鍵、單表策略模式與演進檢視）。
- [TEMPLATE_FIELD_MAPPING_DESIGN.md](./doc/architecture/TEMPLATE_FIELD_MAPPING_DESIGN.md) — 雙層範本對映防腐機制規格書（Level 1 Sheet + Level 2 Header Normalizer）。
- [SPEL_VALIDATION_ENGINE_DESIGN.md](./doc/architecture/SPEL_VALIDATION_ENGINE_DESIGN.md) — SpEL 驗證引擎設計書（`ExcelUtil`、`CustomValidator`、`ValidationUtil`/`VariableUtil` 函式手冊與範例）。

### 2. 系統整合與業務實作指南 (`doc/guides/`)
- [INTEGRATION_AND_EXTENSION_GUIDE.md](./doc/guides/INTEGRATION_AND_EXTENSION_GUIDE.md) — 新增業務範本 4 步驟 SOP、MinIO/S3 串流接入與後續擴充藍圖（Policy CRUD、Redis 快取）。
- [PR_IMPORT_IMPLEMENTATION_GUIDE.md](./doc/guides/PR_IMPORT_IMPLEMENTATION_GUIDE.md) — 請購單（`PR_IMPORT`）批次匯入驗證實作指南。
- [PO_IMPORT_IMPLEMENTATION_GUIDE.md](./doc/guides/PO_IMPORT_IMPLEMENTATION_GUIDE.md) — 採購單（`PO_IMPORT`）批次匯入驗證實作指南。

### 3. 架構演進與重構紀錄 (`doc/records/`)
- [REFACTORING_SCOPE_CHECKLIST.md](./doc/records/REFACTORING_SCOPE_CHECKLIST.md) — 依循 [AGENTS.md](./.agents/AGENTS.md) 進行六角形架構重構之變更對照與驗收清單。

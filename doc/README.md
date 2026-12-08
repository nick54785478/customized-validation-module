# Excel 範本客製驗證 — 設計文件中心 (Design Documentation Index)

本目錄（`doc/`）統一收錄 `customized-validation-module` 的所有架構設計、核心引擎規格、業務實作指南與架構演進紀錄，並依文件性質分為三個子目錄管理：

```text
doc/
├── README.md                                  # 設計文件中心總覽（本頁）
├── architecture/                              # 一、系統架構與核心引擎設計
│   ├── SYSTEM_ARCHITECTURE_DESIGN.md          #   系統總體架構設計書
│   ├── ENTITY_INVENTORY.md                    #   持久化實體設計規格書
│   ├── TEMPLATE_FIELD_MAPPING_DESIGN.md       #   雙層範本對映防腐機制規格說明書
│   └── SPEL_VALIDATION_ENGINE_DESIGN.md       #   SpEL 客製驗證核心引擎設計書
├── guides/                                    # 二、系統整合與業務範本實作指南
│   ├── INTEGRATION_AND_EXTENSION_GUIDE.md     #   系統整合、新增範本 SOP 與擴充藍圖
│   ├── PR_IMPORT_IMPLEMENTATION_GUIDE.md      #   請購單批次匯入 (PR_IMPORT) 實作指南
│   └── PO_IMPORT_IMPLEMENTATION_GUIDE.md      #   採購訂單批次匯入 (PO_IMPORT) 實作指南
└── records/                                   # 三、架構重構與演進紀錄
    └── REFACTORING_SCOPE_CHECKLIST.md         #   六角形架構重構範圍與檢核清單
```

---

## 一、 系統架構與核心設計 (`doc/architecture/`)

聚焦於整體分層架構、防腐正規化機制與驗證核心原理。

| 文件 | 主題涵蓋 | 適用對象 |
| :--- | :--- | :--- |
| [SYSTEM_ARCHITECTURE_DESIGN.md](./architecture/SYSTEM_ARCHITECTURE_DESIGN.md) | 系統定位、六角形分層架構、物件命名規範、`@CustomValidate` AOP 切面與串流防護、資料庫 ER 圖、完整 REST API 規格與例外契約 | 架構師、後端工程師、前端對接人員 |
| [ENTITY_INVENTORY.md](./architecture/ENTITY_INVENTORY.md) | 實體建模定位與去關聯決策、代理鍵/自然鍵設計、屬性分群、單表策略模式（`ValidationPolicy`）、共通設計模式與演進檢視 | 架構師、後端工程師、DBA |
| [TEMPLATE_FIELD_MAPPING_DESIGN.md](./architecture/TEMPLATE_FIELD_MAPPING_DESIGN.md) | Level 1 工作表對映與 Level 2 欄位標題對映之雙層防腐層（Two-Tier ACL）設計、兩階段快速失敗與向下相容規格 | 後端工程師、規則維護人員 |
| [SPEL_VALIDATION_ENGINE_DESIGN.md](./architecture/SPEL_VALIDATION_ENGINE_DESIGN.md) | `ExcelUtil` 解析機制、`CustomValidator` 執行管線、`ROW` / `SHEET` / `VARIABLE` 規則模式、`ValidationUtil` 與 `VariableUtil` 函式參考與撰寫範例 | 規則維護人員、後端工程師 |

---

## 二、 整合與業務實作指南 (`doc/guides/`)

聚焦於如何導入新範本、串接外部系統（REST / MinIO / S3 批次）與具體業務範本落地範例。

| 文件 | 主題涵蓋 | 適用對象 |
| :--- | :--- | :--- |
| [INTEGRATION_AND_EXTENSION_GUIDE.md](./guides/INTEGRATION_AND_EXTENSION_GUIDE.md) | 新增 Excel 範本標準 SOP、REST 與 MinIO/S3 `BatchFileProcessor` 整合步驟、BDD 測試規範、Policy CRUD / Redis 快取 / POI 強化擴充藍圖 | 系統整合工程師、維運與架構演進人員 |
| [PR_IMPORT_IMPLEMENTATION_GUIDE.md](./guides/PR_IMPORT_IMPLEMENTATION_GUIDE.md) | 請購單批次匯入（`PR_IMPORT`）之工作表／欄位對映、SpEL 檢核原則與端到端驗證範例 | 供應鏈/ERP 開發與測試人員 |
| [PO_IMPORT_IMPLEMENTATION_GUIDE.md](./guides/PO_IMPORT_IMPLEMENTATION_GUIDE.md) | 採購訂單批次匯入（`PO_IMPORT`）之雙層防腐配置、SpEL 商業規則與批次串流實作指南 | 供應鏈/ERP 開發與測試人員 |

---

## 三、 演進與重構紀錄 (`doc/records/`)

記錄架構收斂決策、目錄重構對照與階段驗收項目。

| 文件 | 主題涵蓋 | 適用對象 |
| :--- | :--- | :--- |
| [REFACTORING_SCOPE_CHECKLIST.md](./records/REFACTORING_SCOPE_CHECKLIST.md) | 依循 [AGENTS.md](../.agents/AGENTS.md) 進行六角形架構重構之變更對照（Before vs. After）與各階段檢核驗收清單 | 架構師、專案維護人員 |

---

## 四、 建議閱讀路線

1. **初次接觸專案**：[專案 README](../README.md) ➔ [SYSTEM_ARCHITECTURE_DESIGN.md](./architecture/SYSTEM_ARCHITECTURE_DESIGN.md)
2. **撰寫或調整檢核規則**：[SPEL_VALIDATION_ENGINE_DESIGN.md](./architecture/SPEL_VALIDATION_ENGINE_DESIGN.md) ➔ [TEMPLATE_FIELD_MAPPING_DESIGN.md](./architecture/TEMPLATE_FIELD_MAPPING_DESIGN.md)
3. **新增業務範本或對接排程 / MinIO**：[INTEGRATION_AND_EXTENSION_GUIDE.md](./guides/INTEGRATION_AND_EXTENSION_GUIDE.md) ➔ [PO_IMPORT_IMPLEMENTATION_GUIDE.md](./guides/PO_IMPORT_IMPLEMENTATION_GUIDE.md)
4. **了解模組架構演進脈絡**：[REFACTORING_SCOPE_CHECKLIST.md](./records/REFACTORING_SCOPE_CHECKLIST.md)

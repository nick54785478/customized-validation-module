/**
 * 應用層共享定義套件 (Application Shared Definitions)
 * <p>
 * 存放跨分層共用的不可變資料合約載體：
 * <ul>
 *   <li>{@code command}：寫入與操作指令 ({@code V + N + Command})</li>
 *   <li>{@code query}：查詢條件載體 ({@code V + N + Query})</li>
 *   <li>{@code dto}：應用層查詢與結果輸出載體 ({@code N + Gotten/Searched + Result})</li>
 *   <li>{@code vo}：純值物件與常數列舉 ({@code ValidationError}, {@code YesNo})</li>
 * </ul>
 * </p>
 */
package com.example.demo.application.shared;

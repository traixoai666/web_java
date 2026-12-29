package com.supermarket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.supermarket.domain.*;
import com.supermarket.repository.*;
import com.supermarket.modules.pos.QrPaymentService;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Các lỗi phát hiện khi rà soát 29/12/2026: lộ dữ liệu cửa hàng khác, chuyển khoản, snapshot, ca trực và khóa màn hình. */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:review-regression-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "app.jwt.secret=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE=",
    "app.pos.staff-max-discount-percent=20",
    "app.pos.max-cash-change-vnd=5000000",
    "app.payment.webhook-secret=review-regression-secret"
})
@AutoConfigureMockMvc
class ReviewRegressionTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AccountRepository accounts;
    @Autowired EmployeeRepository employees;
    @Autowired WarehouseRepository warehouses;
    @Autowired PasswordEncoder encoder;
    @Autowired AuditLogRepository auditLogs;
    @Autowired PosShiftRepository shifts;

    long storeA, storeB, skuId;
    String manager, staffA, staffB;

    @BeforeEach void seed() throws Exception {
        shifts.findAll().forEach(s -> { s.status = PosShift.Status.CLOSED; shifts.save(s); });
        accounts.deleteAll();
        auditLogs.deleteAll();
        saveAccount("mgr", "ManagerPass123!", "AC-M1", Role.MANAGER, null);
        manager = login("mgr", "ManagerPass123!");
        storeA = createStore("AC-A");
        storeB = createStore("AC-B");
        saveAccount("staffa", "StaffAPass123!", "AC-S1", Role.STAFF, storeA);
        saveAccount("staffb", "StaffBPass123!", "AC-S2", Role.STAFF, storeB);
        staffA = login("staffa", "StaffAPass123!");
        staffB = login("staffb", "StaffBPass123!");

        String code = "AC" + System.nanoTime();
        mvc.perform(auth(post("/api/management/products"), manager).contentType(APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "Nước suối", "active", true,
                                "skus", List.of(Map.of("code", code, "variant", "Chai", "unit", "chai", "unitPrice", 10000, "vatRate", 0))))))
                .andExpect(status().isNoContent());
        skuId = read(mvc.perform(auth(get("/api/pos/skus/by-code/" + code), staffA))).get("id").asLong();
        mvc.perform(auth(post("/api/management/imports"), manager).contentType(APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("warehouseId", storeA,
                                "lines", List.of(Map.of("skuId", skuId, "quantity", 50, "unitCost", 5000))))))
                .andExpect(status().isOk());
    }

    @Test void staffListsOnlyShowOwnStore() throws Exception {
        long shiftId = openShift(staffA, storeA);
        long invoiceId = newInvoice(staffA);

        assertFalse(ids("/api/pos/invoices?limit=200", staffB).contains(invoiceId));
        assertFalse(ids("/api/pos/shifts", staffB).contains(shiftId));
        for (String token : List.of(staffA, manager)) {
            assertTrue(ids("/api/pos/invoices?limit=200", token).contains(invoiceId));
            assertTrue(ids("/api/pos/shifts", token).contains(shiftId));
        }
    }

    @Test void transferCannotBeConfirmedByCashierOrFromAnotherStore() throws Exception {
        long invoiceId = newInvoice(staffA);
        String ref = qr(invoiceId);
        mvc.perform(auth(post("/api/pos/payment-attempts/" + ref + "/simulate-webhook"), staffB)).andExpect(status().isForbidden());
        pay(staffA, invoiceId, Map.of("method", "TRANSFER")).andExpect(status().isForbidden());
        mvc.perform(auth(get("/api/pos/invoices/" + invoiceId), staffA)).andExpect(jsonPath("$.status").value("DRAFT"));

        pay(manager, invoiceId, Map.of("method", "TRANSFER")).andExpect(status().isOk());
        assertEquals(1, auditCount("TRANSFER_MANUAL_CONFIRM"));
    }

    @Test void paidInvoiceKeepsItemNameAfterRename() throws Exception {
        long invoiceId = newInvoice(staffA);
        pay(staffA, invoiceId, Map.of("method", "CASH", "received", 10000)).andExpect(status().isOk());
        for (var p : read(mvc.perform(auth(get("/api/management/products"), manager)))) {
            if (p.get("skus").get(0).get("id").asLong() != skuId) continue;
            mvc.perform(auth(put("/api/management/products/" + p.get("id").asLong()), manager).contentType(APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("name", "Tên mới", "active", true)))).andExpect(status().is2xxSuccessful());
        }
        mvc.perform(auth(get("/api/pos/invoices/" + invoiceId), staffA))
                .andExpect(jsonPath("$.lines[0].name").value("Nước suối Chai"));
    }

    @Test void discontinuedProductCannotBeSoldEvenBySkuId() throws Exception {
        for (var p : read(mvc.perform(auth(get("/api/management/products"), manager)))) {
            if (p.get("skus").get(0).get("id").asLong() != skuId) continue;
            mvc.perform(auth(put("/api/management/products/" + p.get("id").asLong()), manager).contentType(APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("name", "Nước suối", "active", false)))).andExpect(status().is2xxSuccessful());
        }
        mvc.perform(auth(post("/api/pos/invoices"), staffA).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("lines", List.of(Map.of("skuId", skuId, "quantity", 1))))))
                .andExpect(status().isBadRequest());
    }

    @Test void transferArrivingAfterShiftCloseIsAddedToThatShift() throws Exception {
        long shiftId = openShift(staffA, storeA);
        String ref = qr(newInvoice(staffA));
        closeShift(shiftId).andExpect(status().isOk()).andExpect(jsonPath("$.transferSales").value(0));
        webhook(ref, 10000, "BANK-LATE").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));

        var shift = shifts.findById(shiftId).orElseThrow();
        assertEquals(0, shift.transferSales.compareTo(new java.math.BigDecimal("10000")));
        assertEquals(PosShift.Status.CLOSED, shift.status);
        assertEquals(1, auditCount("SHIFT_LATE_TRANSFER"));
    }

    @Test void cashForDraftFromClosedShiftBelongsToCurrentShift() throws Exception {
        long first = openShift(staffA, storeA);
        long invoiceId = newInvoice(staffA);
        closeShift(first).andExpect(status().isOk());
        long second = openShift(staffA, storeA);
        pay(staffA, invoiceId, Map.of("method", "CASH", "received", 10000)).andExpect(status().isOk())
                .andExpect(jsonPath("$.shiftId").value(second));
        closeShift(second).andExpect(jsonPath("$.cashSales").value(10000));
    }

    @Test void secondPaymentForSameInvoiceIsFlaggedForRefundOnce() throws Exception {
        long invoiceId = newInvoice(staffA);
        String ref = qr(invoiceId);
        pay(staffA, invoiceId, Map.of("method", "CASH", "received", 10000)).andExpect(status().isOk());
        for (int i = 0; i < 2; i++)
            webhook(ref, 10000, "BANK-2").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REFUND_REQUIRED"));
        assertEquals(1, auditCount("PAYMENT_REFUND_NEEDED"));

        // Lượt QR đã hủy vì sửa giỏ: vẫn trả 409 nhưng phải còn dấu vết
        long draft = newInvoice(staffA);
        String oldRef = qr(draft);
        mvc.perform(auth(put("/api/pos/invoices/" + draft), staffA).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("lines", List.of(Map.of("skuId", skuId, "quantity", 2)))))).andExpect(status().isOk());
        webhook(oldRef, 10000, "BANK-3").andExpect(status().isConflict());
        assertEquals(2, auditCount("PAYMENT_REFUND_NEEDED"));
    }

    @Test void concurrentOpenShiftCreatesOnlyOneShift() throws Exception {
        var pool = Executors.newFixedThreadPool(4);
        try {
            Callable<Integer> open = () -> mvc.perform(auth(post("/api/pos/shifts/open"), staffB).contentType(APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("warehouseId", storeB, "openingCash", 0)))).andReturn().getResponse().getStatus();
            int ok = 0;
            for (var f : pool.invokeAll(List.of(open, open, open, open))) {
                int status = f.get();
                assertTrue(status == 200 || status == 409, "HTTP " + status);
                if (status == 200) ok++;
            }
            assertEquals(1, ok);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void screenLockSurvivesRefreshUntilPinIsEntered() throws Exception {
        var res = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("accountName", "staffa", "password", "StaffAPass123!")))).andReturn().getResponse();
        String token = json.readTree(res.getContentAsString()).get("accessToken").asText();
        Cookie cookie = res.getCookie("MC_SHIFT");

        refreshShowsLocked(cookie, false);
        mvc.perform(auth(post("/api/auth/lock"), token).cookie(cookie)).andExpect(status().isNoContent());
        refreshShowsLocked(cookie, true);
        unlock(token, cookie, "sai-mat-khau").andExpect(status().isUnauthorized());
        refreshShowsLocked(cookie, true);
        unlock(token, cookie, "StaffAPass123!").andExpect(status().isOk());
        refreshShowsLocked(cookie, false);
    }

    // ---- helpers ----

    private void refreshShowsLocked(Cookie cookie, boolean locked) throws Exception {
        mvc.perform(post("/api/auth/refresh").cookie(cookie).header("X-Requested-With", "MarketChain"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.screenLocked").value(locked));
    }

    private org.springframework.test.web.servlet.ResultActions unlock(String token, Cookie cookie, String pin) throws Exception {
        return mvc.perform(auth(post("/api/auth/unlock-pin"), token).cookie(cookie).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("pinCode", pin))));
    }

    private long newInvoice(String token) throws Exception {
        return createInvoice(token, Map.of("lines", List.of(Map.of("skuId", skuId, "quantity", 1)))).get("id").asLong();
    }

    private String qr(long invoiceId) throws Exception {
        return read(mvc.perform(auth(post("/api/pos/invoices/" + invoiceId + "/qr-attempt"), staffA))
                .andExpect(status().isOk())).get("merchantOrderRef").asText();
    }

    private org.springframework.test.web.servlet.ResultActions pay(String token, long id, Map<String, Object> body) throws Exception {
        return mvc.perform(auth(post("/api/pos/invoices/" + id + "/pay"), token).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private org.springframework.test.web.servlet.ResultActions webhook(String ref, int amount, String tx) throws Exception {
        byte[] body = json.writeValueAsBytes(Map.of("merchantOrderRef", ref, "amount", amount, "transactionId", tx));
        return mvc.perform(post("/api/payments/webhook").contentType(APPLICATION_JSON).content(body)
                .header(QrPaymentService.SIGNATURE_HEADER, QrPaymentService.hmacSha256Hex(body, "review-regression-secret")));
    }

    private long openShift(String token, long warehouseId) throws Exception {
        return read(mvc.perform(auth(post("/api/pos/shifts/open"), token).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("warehouseId", warehouseId, "openingCash", 0))))
                .andExpect(status().isOk())).get("id").asLong();
    }

    private org.springframework.test.web.servlet.ResultActions closeShift(long id) throws Exception {
        return mvc.perform(auth(post("/api/pos/shifts/" + id + "/close"), staffA).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("closingCashActual", 0))));
    }

    private List<Long> ids(String url, String token) throws Exception {
        var out = new java.util.ArrayList<Long>();
        read(mvc.perform(auth(get(url), token)).andExpect(status().isOk())).forEach(n -> out.add(n.get("id").asLong()));
        return out;
    }

    private long auditCount(String action) {
        return auditLogs.findAll().stream().filter(a -> a.actionType.equals(action)).count();
    }

    private void saveAccount(String username, String password, String code, Role role, Long warehouseId) {
        var emp = employees.findAll().stream().filter(e -> e.employeeCode.equals(code)).findFirst().orElseGet(() -> {
            var e = new Employee();
            e.employeeCode = code;
            e.fullName = username;
            return e;
        });
        emp.defaultWarehouse = warehouseId == null ? null : warehouses.findById(warehouseId).orElseThrow();
        emp = employees.save(emp);
        var acc = new Account();
        acc.accountName = username;
        acc.passwordHash = encoder.encode(password);
        acc.role = role;
        acc.employee = emp;
        accounts.save(acc);
    }

    private long createStore(String code) throws Exception {
        var existing = warehouses.findAll().stream().filter(w -> w.code.equals(code)).findFirst();
        if (existing.isPresent()) return existing.get().id;
        return read(mvc.perform(auth(post("/api/management/warehouses"), manager).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("code", code, "name", "Cửa hàng " + code, "type", "RETAIL"))))
                .andExpect(status().isOk())).get("id").asLong();
    }

    private JsonNode createInvoice(String token, Map<String, Object> body) throws Exception {
        return read(mvc.perform(auth(post("/api/pos/invoices"), token).contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(body))).andExpect(status().isOk()));
    }

    private String login(String username, String password) throws Exception {
        return read(mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("accountName", username, "password", password))))
                .andExpect(status().isOk())).get("accessToken").asText();
    }

    private static MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder req, String token) {
        return req.header("Authorization", "Bearer " + token);
    }

    private JsonNode read(org.springframework.test.web.servlet.ResultActions actions) throws Exception {
        return json.readTree(actions.andReturn().getResponse().getContentAsString());
    }
}

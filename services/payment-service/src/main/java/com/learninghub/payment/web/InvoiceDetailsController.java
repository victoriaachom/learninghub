package com.learninghub.payment.web;

import java.util.List;
import java.util.Map;

import com.learninghub.payment.service.PaymentService;
import com.learninghub.payment.service.PaymentService.InvoiceInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Invoices (payment-service, Victoria Achom): the details view used by View Details / Receipt, plus invoice
 * CRUD. Students read their own; writes are admin-only (SecurityConfig). Logic lives in {@link PaymentService}.
 */
@Tag(name = "Invoice details", description = "One invoice with status, tuition breakdown, payment method, receipt and timeline")
@RestController
@RequestMapping("/api/payments/invoices")
public class InvoiceDetailsController {

    private final PaymentService service;

    public InvoiceDetailsController(PaymentService service) {
        this.service = service;
    }

    @Operation(summary = "Invoice details", description = "The invoice as shown by View Details / Receipt: computed status (Paid, Overdue, Upcoming, Scheduled), "
            + "tuition breakdown from the invoice's own lines (one per billed course, frozen at billing time; courseId references enrollment-service), payment method and date, "
            + "receipt number, timeline and whether it can be paid now. Owner or admin only.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
            {"id":10,"description":"Q2 · Winter 2026 Tuition","termId":"q2-2026","term":"Q2 · Winter 2026","amount":"$1,600.00","amountValue":1600.00,"dueDate":"Oct 26, 2026","issuedOn":"Sep 26, 2026",
             "status":"Upcoming","daysUntilDue":30,"paidOn":null,"method":null,"receiptNumber":null,"canPay":true,
             "breakdown":[{"courseId":"ap-precalc","subject":"AP Pre Calculus","gradeLevel":null,"credits":null,"amount":"$320.00"},{"courseId":"ap-chemistry","subject":"AP Chemistry","gradeLevel":null,"credits":null,"amount":"$320.00"}],
             "breakdownTotal":"$1,600.00","timeline":[{"label":"Invoice issued","date":"Sep 26, 2026","done":true},{"label":"Due","date":"Oct 26, 2026","done":false},{"label":"Paid","date":null,"done":false}]}
            """)))
    @ApiResponse(responseCode = "403", description = "Not the owner (and not an admin)")
    @ApiResponse(responseCode = "404", description = "Unknown invoice")
    @GetMapping("/{id}/details")
    public Map<String, Object> details(@PathVariable Long id) {
        return service.details(id);
    }

    @Operation(summary = "Invoices", description = "Raw invoices with their lines: every invoice for an admin, the caller's own for a student.")
    @GetMapping
    public List<Map<String, Object>> list() {
        return service.listInvoices();
    }

    @Operation(summary = "One invoice", description = "Owner or admin; 403 otherwise, 404 when it does not exist.")
    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable Long id) {
        return service.getInvoice(id);
    }

    @Operation(summary = "Create an invoice (admin)", description = "Body: username, termId, description, dueDate, amount or lines "
            + "[{courseId, description, amount}], optional status (Paid, Upcoming, Scheduled, Pending), paidOn, methodId. "
            + "One invoice per student per term: 409 for a duplicate.")
    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@RequestBody InvoiceInput body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.createInvoice(body));
    }

    @Operation(summary = "Update an invoice (admin)", description = "Same body as create; lines are replaced when given.")
    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable Long id, @RequestBody InvoiceInput body) {
        return service.updateInvoice(id, body);
    }

    @Operation(summary = "Delete an invoice (admin)", description = "204; its lines are deleted with it.")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        service.deleteInvoice(id);
    }
}

package com.learninghub.payment.web;

import java.util.List;
import java.util.Map;

import com.learninghub.payment.service.PaymentService;
import com.learninghub.payment.service.PaymentService.BillingInput;
import com.learninghub.payment.service.PaymentService.CardInput;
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
 * Payment views, paying, and the caller's cards and billing profile (payment-service, Victoria Achom).
 * The logic lives in {@link PaymentService}; access rules are in SecurityConfig.
 */
@Tag(name = "Payments", description = "Term tuition invoices, cards and billing profile of the caller; admins get the school-wide view with a username on every row.")
@RestController
@RequestMapping("/api/payments")
public class PaymentsController {

    private final PaymentService service;

    public PaymentsController(PaymentService service) {
        this.service = service;
    }

    @Operation(summary = "Payment summary", description = "Student: Total Paid / Upcoming / Pending / Amount Due (a student with no invoice for the current term is billed first from their enrolled courses). Admin: Total Collected / Outstanding / Overdue / Students Billed across all users.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "student", value = "{\"stats\":[{\"label\":\"Total Paid\",\"value\":\"$1,600.00\",\"sub\":\"1 payment\",\"color\":\"blue\",\"icon\":\"paid\"},{\"label\":\"Upcoming Payment\",\"value\":\"$1,600.00\",\"sub\":\"Due Oct 26, 2026\",\"color\":\"purple\",\"icon\":\"upcoming\"},{\"label\":\"Pending\",\"value\":\"$0.00\",\"sub\":\"No pending payments\",\"color\":\"amber\",\"icon\":\"pending\"},{\"label\":\"Amount Due\",\"value\":\"$0.00\",\"sub\":\"All up to date\",\"color\":\"green\",\"icon\":\"due\"}]}"), @ExampleObject(name = "admin (school-wide)", value = "{\"stats\":[{\"label\":\"Total Collected\",\"value\":\"$35,520.00\",\"sub\":\"29 payments\",\"color\":\"blue\",\"icon\":\"paid\"},{\"label\":\"Outstanding\",\"value\":\"$66,880.00\",\"sub\":\"55 open invoices\",\"color\":\"purple\",\"icon\":\"upcoming\"},{\"label\":\"Overdue\",\"value\":\"$4,800.00\",\"sub\":\"4 invoices\",\"color\":\"amber\",\"icon\":\"pending\"},{\"label\":\"Students Billed\",\"value\":\"21\",\"sub\":\"\",\"color\":\"green\",\"icon\":\"due\"}],\"scope\":\"school\"}")}))
    @GetMapping("/summary")
    public Map<String, Object> summary() {
        return service.summary();
    }

    @Operation(summary = "Unpaid invoices", description = "Unpaid invoices by due date (a student with no invoice for the current term is billed first: one line per enrolled course, $320 each); the first one gets action 'Pay Now'. Admin rows carry username.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "[{\"id\":94,\"dueDate\":\"Oct 26, 2026\",\"description\":\"Q2 · Winter 2026 Tuition\",\"termId\":\"q2-2026\",\"amount\":\"$1,600.00\",\"status\":\"Upcoming\",\"action\":\"Pay Now\"},{\"id\":95,\"dueDate\":\"Jan 19, 2027\",\"description\":\"Q3 · Winter 2027 Tuition\",\"termId\":\"q3-2027\",\"amount\":\"$1,600.00\",\"status\":\"Scheduled\",\"action\":\"View Details\"}]")}))
    @GetMapping("/upcoming")
    public List<Map<String, Object>> upcoming() {
        return service.upcoming();
    }

    @Operation(summary = "Paid invoices", description = "Paid invoices, newest first. Admin rows carry username.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "[{\"id\":93,\"date\":\"Aug 20, 2026\",\"description\":\"Q1 · Fall 2026 Tuition\",\"termId\":\"q1-2026\",\"amount\":\"$1,600.00\",\"status\":\"Paid\"}]")}))
    @GetMapping("/history")
    public List<Map<String, Object>> history() {
        return service.history();
    }

    @Operation(summary = "My cards", description = "The caller's payment methods.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "[{\"id\":1,\"brand\":\"Visa\",\"last4\":\"4242\",\"expires\":\"08/2028\",\"isDefault\":true},{\"id\":2,\"brand\":\"Mastercard\",\"last4\":\"5678\",\"expires\":\"03/2027\",\"isDefault\":false}]")}))
    @GetMapping("/methods")
    public List<Map<String, Object>> methods() {
        return service.methods();
    }

    @Operation(summary = "Add a card", description = "Body: brand, last4 (exactly 4 digits), expires (MM/YYYY), isDefault. "
            + "Only the last 4 digits are ever stored. The first card, or one marked default, becomes the default.")
    @PostMapping("/methods")
    public ResponseEntity<Map<String, Object>> addMethod(@RequestBody CardInput body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.addMethod(body));
    }

    @Operation(summary = "Update one of my cards", description = "403 for someone else's card.")
    @PutMapping("/methods/{id}")
    public Map<String, Object> updateMethod(@PathVariable Long id, @RequestBody CardInput body) {
        return service.updateMethod(id, body);
    }

    @Operation(summary = "Remove one of my cards", description = "204; invoices paid with it keep their history.")
    @DeleteMapping("/methods/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMethod(@PathVariable Long id) {
        service.deleteMethod(id);
    }

    @Operation(summary = "My billing profile", description = "404 when the caller has no billing profile.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "{\"name\":\"John Smith\",\"email\":\"john.smith@gmail.com\",\"address\":\"1234 Oak Ave, Sunnyvale, CA 94086\"}")}))
    @GetMapping("/billing")
    public Map<String, Object> billing() {
        return service.billing();
    }

    @Operation(summary = "Create or update my billing profile", description = "Body: name (required), email, address.")
    @PutMapping("/billing")
    public Map<String, Object> saveBilling(@RequestBody BillingInput body) {
        return service.saveBilling(body);
    }

    @Operation(summary = "Delete my billing profile", description = "204, or 404 when there is none.")
    @DeleteMapping("/billing")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteBilling() {
        service.deleteBilling();
    }

    /**
     * Pay an invoice. Body may be an upcoming row ({id,...}), {description,...} or just
     * {amount, method} from the side panel — in that case the next unpaid invoice is paid.
     */
    @Operation(summary = "Pay an invoice", description = "Finds the caller's invoice by id, else by description, else the next unpaid one; marks it Paid today with the given/default card and returns the updated row.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "{\"id\":94,\"description\":\"Q2 · Winter 2026 Tuition\",\"termId\":\"q2-2026\",\"amount\":\"$1,600.00\",\"date\":\"Sep 27, 2026\",\"status\":\"Paid\",\"methodId\":1}")}))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = false, content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "by id", value = "{\"id\": 94}"), @ExampleObject(name = "by description", value = "{\"description\": \"Q2 · Winter 2026 Tuition\"}"), @ExampleObject(name = "next unpaid with a card", value = "{\"amount\": \"$1,600.00\", \"methodId\": 1}")}))
    @PostMapping("/pay")
    public Map<String, Object> pay(@RequestBody(required = false) Map<String, Object> body) {
        return service.pay(body);
    }
}

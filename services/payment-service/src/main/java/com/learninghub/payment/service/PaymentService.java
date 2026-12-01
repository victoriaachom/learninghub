package com.learninghub.payment.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.learninghub.payment.common.CurrentUser;
import com.learninghub.payment.common.Fmt;
import com.learninghub.payment.common.NotFoundException;
import com.learninghub.payment.common.ServiceClient;
import com.learninghub.payment.common.TermBilling;
import com.learninghub.payment.domain.BillingProfile;
import com.learninghub.payment.domain.Invoice;
import com.learninghub.payment.domain.InvoiceLine;
import com.learninghub.payment.domain.PaymentMethod;
import com.learninghub.payment.repo.BillingProfileRepository;
import com.learninghub.payment.repo.InvoiceLineRepository;
import com.learninghub.payment.repo.InvoiceRepository;
import com.learninghub.payment.repo.PaymentMethodRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Business logic for payment-service (Victoria Achom).
 *
 * <p><b>Term invoices.</b> A student has one tuition invoice per term with one $320 line per course.
 * The first time a student opens the summary or the unpaid list in a term with no invoice yet, it is
 * raised from their enrolments: the current term comes from schedule-service (GET /api/schedule/terms)
 * and the courses from enrollment-service (GET /api/enrollment/my-classes), both called with the
 * student's own bearer token (ServiceClient forwards it). Lines are frozen at billing time.
 *
 * <p><b>Displayed status</b> is computed per student, so it never goes stale:
 * Paid → paid; Overdue → unpaid and past due; Pending → stored as Pending (awaiting confirmation);
 * Upcoming → the student's earliest open invoice; Scheduled → every later one.
 *
 * <p>Response formats are the team API contract the front end relies on.
 */
@Slf4j
@Service
@Transactional(readOnly = true)
public class PaymentService {

    public static final BigDecimal PER_SUBJECT = TermBilling.PER_SUBJECT;
    private static final int ISSUED_DAYS_BEFORE_DUE = 30;
    private static final Set<String> STORED_STATUSES =
            Set.of(Invoice.PAID, Invoice.UPCOMING, Invoice.SCHEDULED, Invoice.PENDING);
    private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<Map<String, Object>> OBJ = new ParameterizedTypeReference<>() {};

    private final InvoiceRepository invoices;
    private final InvoiceLineRepository lines;
    private final PaymentMethodRepository methods;
    private final BillingProfileRepository billing;
    private final TermBilling termBilling;
    private final ServiceClient client;

    public PaymentService(InvoiceRepository invoices, InvoiceLineRepository lines, PaymentMethodRepository methods,
                          BillingProfileRepository billing, TermBilling termBilling, ServiceClient client) {
        this.invoices = invoices;
        this.lines = lines;
        this.methods = methods;
        this.billing = billing;
        this.termBilling = termBilling;
        this.client = client;
    }

    // ===================================================================== views

    @Transactional
    public Map<String, Object> summary() {
        if (CurrentUser.isAdmin()) return adminSummary();
        String user = CurrentUser.username();
        raiseTermInvoiceIfMissing(user);
        LocalDate today = LocalDate.now();
        List<Invoice> mine = invoices.findByUsernameOrderByDueDateAscIdAsc(user);
        List<Invoice> paid = mine.stream().filter(Invoice::isPaid).toList();
        List<Invoice> open = mine.stream().filter(i -> !i.isPaid()).toList();
        List<Invoice> overdue = open.stream().filter(i -> i.getDueDate().isBefore(today)).toList();
        Optional<Invoice> next = open.stream().filter(i -> !i.getDueDate().isBefore(today)).findFirst();
        // amount due now = everything overdue + the next invoice when it falls due within 30 days
        BigDecimal dueNow = sum(overdue).add(next.filter(i -> !i.getDueDate().isAfter(today.plusDays(30)))
                .map(Invoice::getAmount).orElse(BigDecimal.ZERO));

        List<Map<String, Object>> stats = new ArrayList<>();
        stats.add(stat("Total Paid", Fmt.money(sum(paid)), count(paid.size(), "payment"), "blue", "paid"));
        stats.add(stat("Upcoming Payment", Fmt.money(next.map(Invoice::getAmount).orElse(BigDecimal.ZERO)),
                next.map(i -> "Due " + Fmt.date(i.getDueDate())).orElse("Nothing scheduled"), "purple", "upcoming"));
        stats.add(stat("Pending", Fmt.money(sum(overdue)),
                overdue.isEmpty() ? "No pending payments" : count(overdue.size(), "overdue invoice"), "amber", "pending"));
        stats.add(stat("Amount Due", Fmt.money(dueNow),
                dueNow.signum() == 0 ? "All up to date" : "Due within 30 days", "green", "due"));
        return Map.of("stats", stats);
    }

    /** Admin: school-wide totals over every student's invoices. */
    private Map<String, Object> adminSummary() {
        LocalDate today = LocalDate.now();
        List<Invoice> all = invoices.findAllByOrderByDueDateAscIdAsc();
        List<Invoice> paid = all.stream().filter(Invoice::isPaid).toList();
        List<Invoice> open = all.stream().filter(i -> !i.isPaid()).toList();
        List<Invoice> overdue = open.stream().filter(i -> i.getDueDate().isBefore(today)).toList();
        long students = all.stream().map(Invoice::getUsername).distinct().count();
        List<Map<String, Object>> stats = new ArrayList<>();
        stats.add(stat("Total Collected", Fmt.money(sum(paid)), count(paid.size(), "payment"), "blue", "paid"));
        stats.add(stat("Outstanding", Fmt.money(sum(open)), count(open.size(), "open invoice"), "purple", "upcoming"));
        stats.add(stat("Overdue", Fmt.money(sum(overdue)), overdue.isEmpty() ? "Nothing overdue" : overdue.size() + " overdue", "amber", "pending"));
        stats.add(stat("Students Billed", String.valueOf(students), "With at least one invoice", "green", "due"));
        return Map.of("stats", stats, "scope", "school");
    }

    /** Unpaid invoices by due date; a student's first row is "Pay Now", admin rows carry the username. */
    @Transactional
    public List<Map<String, Object>> upcoming() {
        boolean admin = CurrentUser.isAdmin();
        if (!admin) raiseTermInvoiceIfMissing(CurrentUser.username());
        List<Invoice> rows = visible().stream().filter(i -> !i.isPaid()).toList();
        Map<String, Long> firstOpen = firstOpenByUser(rows);
        List<Map<String, Object>> out = new ArrayList<>();
        boolean first = true;
        for (Invoice i : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", i.getId()); m.put("dueDate", Fmt.date(i.getDueDate())); m.put("description", i.getDescription());
            m.put("termId", i.getTermId()); m.put("amount", Fmt.money(i.getAmount())); m.put("status", displayStatus(i, firstOpen));
            m.put("action", !admin && first ? "Pay Now" : "View Details");
            if (admin) m.put("username", i.getUsername());
            out.add(m);
            first = false;
        }
        return out;
    }

    /** Paid invoices, newest payment first. */
    public List<Map<String, Object>> history() {
        boolean admin = CurrentUser.isAdmin();
        List<Invoice> rows = visible().stream().filter(Invoice::isPaid)
                .sorted(Comparator.comparing((Invoice i) -> i.getPaidOn() != null ? i.getPaidOn() : i.getDueDate()).reversed()
                        .thenComparing(Invoice::getId, Comparator.reverseOrder()))
                .toList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Invoice i : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", i.getId()); m.put("date", Fmt.date(i.getPaidOn() != null ? i.getPaidOn() : i.getDueDate()));
            m.put("description", i.getDescription()); m.put("termId", i.getTermId());
            m.put("amount", Fmt.money(i.getAmount())); m.put("status", Invoice.PAID);
            if (admin) m.put("username", i.getUsername());
            out.add(m);
        }
        return out;
    }

    public List<Map<String, Object>> methods() {
        return methods.findByUsernameOrderByIsDefaultDescIdAsc(CurrentUser.username()).stream()
                .map(PaymentService::methodJson).toList();
    }

    public Map<String, Object> billing() {
        String user = CurrentUser.username();
        return billingJson(billing.findByUsername(user).orElseThrow(() -> new NotFoundException("billing profile for", user)));
    }

    /** One invoice as shown by View Details / Receipt. Owner or admin only. */
    public Map<String, Object> details(Long id) {
        Invoice inv = invoices.findById(id).orElseThrow(() -> new NotFoundException("invoice", id));
        boolean owner = inv.getUsername().equals(CurrentUser.username());
        if (!owner && !CurrentUser.isAdmin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "not your invoice");

        LocalDate today = LocalDate.now();
        boolean paid = inv.isPaid();
        String status = displayStatus(inv, firstOpenByUser(invoices.findByUsernameOrderByDueDateAscIdAsc(inv.getUsername())));
        LocalDate issued = inv.getDueDate().minusDays(ISSUED_DAYS_BEFORE_DUE);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", inv.getId());
        out.put("description", inv.getDescription());
        out.put("termId", inv.getTermId());
        String termName = termBilling.termName(inv.getTermId());
        out.put("term", termName != null ? termName : inv.getDescription().replaceAll("\\s*Tuition$", ""));
        out.put("amount", Fmt.money(inv.getAmount()));
        out.put("amountValue", inv.getAmount());
        out.put("dueDate", Fmt.date(inv.getDueDate()));
        out.put("issuedOn", Fmt.date(issued));
        out.put("status", status);
        out.put("daysUntilDue", paid ? null : ChronoUnit.DAYS.between(today, inv.getDueDate()));
        out.put("paidOn", Fmt.date(inv.getPaidOn()));
        Map<String, Object> method = null;
        if (inv.getMethodId() != null) {
            method = methods.findById(inv.getMethodId())
                    .<Map<String, Object>>map(m -> Map.of("brand", m.getBrand(), "last4", m.getLast4(), "expires", m.getExpires()))
                    .orElse(null);
        }
        out.put("method", method);
        out.put("receiptNumber", paid ? String.format("LH-%06d", inv.getId()) : null);
        out.put("canPay", !paid && owner);

        // the invoice's own lines (frozen at billing time); grade level and credits looked up from enrollment-service
        List<InvoiceLine> own = lines.findByInvoiceIdOrderByIdAsc(inv.getId());
        Map<String, Map<String, Object>> catalog = own.isEmpty() ? Map.of() : courses();
        List<Map<String, Object>> breakdown = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (InvoiceLine l : own) {
            Map<String, Object> c = catalog.get(l.getCourseId());
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("courseId", l.getCourseId()); line.put("subject", l.getDescription());
            line.put("gradeLevel", c == null ? null : firstNonNull(c.get("gradeLevelName"), c.get("gradeLevel")));
            line.put("credits", c == null ? null : c.get("credits"));
            line.put("amount", Fmt.money(l.getAmount()));
            breakdown.add(line);
            total = total.add(l.getAmount());
        }
        if (breakdown.isEmpty()) {   // an invoice without lines: one tuition line
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("courseId", null); line.put("subject", "Tuition"); line.put("gradeLevel", null);
            line.put("credits", null); line.put("amount", Fmt.money(inv.getAmount()));
            breakdown.add(line);
            total = inv.getAmount();
        }
        out.put("breakdown", breakdown);
        out.put("breakdownTotal", Fmt.money(total));
        List<Map<String, Object>> timeline = new ArrayList<>();
        timeline.add(step("Invoice issued", Fmt.date(issued), !issued.isAfter(today)));
        timeline.add(step("Due", Fmt.date(inv.getDueDate()), paid || !inv.getDueDate().isAfter(today)));
        timeline.add(step("Paid", Fmt.date(inv.getPaidOn()), paid));
        out.put("timeline", timeline);
        return out;
    }

    /**
     * Pay one of the caller's invoices: by {@code id}, else by {@code description}, else the next unpaid one.
     * The card is {@code methodId}, else a label like "Visa •••• 4242" in {@code method}, else the default card.
     * 403 for someone else's invoice, 409 when it is already paid.
     */
    @Transactional
    public Map<String, Object> pay(Map<String, Object> body) {
        String user = CurrentUser.username();
        Map<String, Object> b = body == null ? Map.of() : body;
        Invoice inv;
        if (b.get("id") != null) {
            Long id = toLong(b.get("id"), "id");
            inv = invoices.findById(id).orElseThrow(() -> new NotFoundException("invoice", id));
            if (!inv.getUsername().equals(user)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "not your invoice");
        } else if (b.get("description") != null) {
            String description = String.valueOf(b.get("description"));
            inv = invoices.findFirstByUsernameAndDescriptionAndStatusNot(user, description, Invoice.PAID)
                    .orElseThrow(() -> new NotFoundException("unpaid invoice", description));
        } else {
            inv = invoices.findByUsernameAndStatusNotOrderByDueDateAscIdAsc(user, Invoice.PAID).stream().findFirst()
                    .orElseThrow(() -> new NotFoundException("unpaid invoice for", user));
        }
        if (inv.isPaid()) throw new ResponseStatusException(HttpStatus.CONFLICT, "invoice " + inv.getId() + " is already paid");

        Long methodId = null;
        if (b.get("methodId") != null) {
            Long requested = toLong(b.get("methodId"), "methodId");
            methodId = methods.findById(requested).filter(m -> m.getUsername().equals(user)).map(PaymentMethod::getId)
                    .orElseThrow(() -> badRequest("unknown card " + requested));
        } else if (b.get("method") instanceof String label) {   // "Visa •••• 4242" from the side panel
            methodId = methods.findByUsernameOrderByIsDefaultDescIdAsc(user).stream()
                    .filter(m -> label.contains(m.getLast4())).map(PaymentMethod::getId).findFirst().orElse(null);
        }
        if (methodId == null) methodId = methods.findFirstByUsernameAndIsDefaultTrue(user).map(PaymentMethod::getId).orElse(null);

        inv.setStatus(Invoice.PAID);
        inv.setPaidOn(LocalDate.now());
        inv.setMethodId(methodId);
        invoices.save(inv);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", inv.getId()); m.put("description", inv.getDescription()); m.put("termId", inv.getTermId());
        m.put("amount", Fmt.money(inv.getAmount())); m.put("date", Fmt.date(inv.getPaidOn()));
        m.put("status", inv.getStatus()); m.put("methodId", inv.getMethodId());
        return m;
    }

    // ===================================================================== invoice CRUD (writes: admin)

    public List<Map<String, Object>> listInvoices() {
        return visible().stream().map(this::invoiceJson).toList();
    }

    public Map<String, Object> getInvoice(Long id) {
        Invoice inv = invoices.findById(id).orElseThrow(() -> new NotFoundException("invoice", id));
        if (!CurrentUser.isAdmin() && !inv.getUsername().equals(CurrentUser.username())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "not your invoice");
        }
        return invoiceJson(inv);
    }

    @Transactional
    public Map<String, Object> createInvoice(InvoiceInput in) {
        validate(in);
        if (invoices.findFirstByUsernameAndTermId(in.username(), in.termId()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, in.username() + " already has an invoice for term " + in.termId());
        }
        Invoice inv = new Invoice();
        apply(inv, in);
        inv = invoices.save(inv);
        replaceLines(inv, in);
        return invoiceJson(inv);
    }

    @Transactional
    public Map<String, Object> updateInvoice(Long id, InvoiceInput in) {
        validate(in);
        Invoice inv = invoices.findById(id).orElseThrow(() -> new NotFoundException("invoice", id));
        boolean keyChanged = !inv.getUsername().equals(in.username()) || !inv.getTermId().equals(in.termId());
        if (keyChanged && invoices.findFirstByUsernameAndTermId(in.username(), in.termId()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, in.username() + " already has an invoice for term " + in.termId());
        }
        apply(inv, in);
        inv = invoices.save(inv);
        if (in.lines() != null) replaceLines(inv, in);
        return invoiceJson(inv);
    }

    @Transactional
    public void deleteInvoice(Long id) {
        if (!invoices.existsById(id)) throw new NotFoundException("invoice", id);
        lines.deleteByInvoiceId(id);
        invoices.deleteById(id);
    }

    /** Body of POST/PUT /invoices. amount may be left out when lines are given (it is then their sum). */
    public record InvoiceInput(String username, String termId, String description, BigDecimal amount, LocalDate dueDate,
                               String status, LocalDate paidOn, Long methodId, List<LineInput> lines) {}

    public record LineInput(String courseId, String description, BigDecimal amount) {}

    // ===================================================================== cards and billing profile (the caller's own)

    @Transactional
    public Map<String, Object> addMethod(CardInput in) {
        validate(in);
        String user = CurrentUser.username();
        PaymentMethod card = new PaymentMethod();
        card.setUsername(user);
        card.setBrand(in.brand().trim());
        card.setLast4(in.last4());
        card.setExpires(in.expires());
        boolean first = methods.findByUsernameOrderByIsDefaultDescIdAsc(user).isEmpty();
        boolean makeDefault = first || Boolean.TRUE.equals(in.isDefault());
        if (makeDefault) clearDefault(user);
        card.setDefault(makeDefault);
        return methodJson(methods.save(card));
    }

    @Transactional
    public Map<String, Object> updateMethod(Long id, CardInput in) {
        validate(in);
        PaymentMethod card = ownCard(id);
        card.setBrand(in.brand().trim());
        card.setLast4(in.last4());
        card.setExpires(in.expires());
        if (Boolean.TRUE.equals(in.isDefault()) && !card.isDefault()) {
            clearDefault(card.getUsername());
            card.setDefault(true);
        }
        return methodJson(methods.save(card));
    }

    @Transactional
    public void deleteMethod(Long id) {
        methods.delete(ownCard(id));   // invoices paid with it keep their history (method_id becomes null)
    }

    public record CardInput(String brand, String last4, String expires, Boolean isDefault) {}

    @Transactional
    public Map<String, Object> saveBilling(BillingInput in) {
        if (in == null || in.name() == null || in.name().isBlank()) throw badRequest("name is required");
        if (in.email() != null && !in.email().isBlank() && !in.email().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
            throw badRequest("email is not valid");
        }
        String user = CurrentUser.username();
        BillingProfile p = billing.findByUsername(user).orElseGet(BillingProfile::new);
        p.setUsername(user);
        p.setName(in.name().trim());
        p.setEmail(in.email());
        p.setAddress(in.address());
        return billingJson(billing.save(p));
    }

    @Transactional
    public void deleteBilling() {
        String user = CurrentUser.username();
        billing.delete(billing.findByUsername(user).orElseThrow(() -> new NotFoundException("billing profile for", user)));
    }

    public record BillingInput(String name, String email, String address) {}

    // ===================================================================== term billing

    /**
     * A student with no invoice for the current term gets one: one $320 line per enrolled course.
     * Does nothing for admins, or when schedule-service or enrollment-service cannot be reached.
     */
    private void raiseTermInvoiceIfMissing(String user) {
        if (!CurrentUser.isStudent()) return;
        Map<String, Object> term = termBilling.currentTerm();
        if (term == null || term.get("id") == null) return;
        String termId = String.valueOf(term.get("id"));
        if (invoices.findFirstByUsernameAndTermId(user, termId).isPresent()) return;

        Map<String, Object> mine = client.get("enrollment-service", "/api/enrollment/my-classes", OBJ, Map.of());
        if (!(mine.get("classes") instanceof List<?> classes) || classes.isEmpty()) return;
        List<InvoiceLine> newLines = new ArrayList<>();
        for (Object c : classes) {
            if (!(c instanceof Map<?, ?> m) || m.get("id") == null) continue;
            InvoiceLine l = new InvoiceLine();
            l.setCourseId(String.valueOf(m.get("id")));
            l.setDescription(m.get("name") == null ? String.valueOf(m.get("id")) : String.valueOf(m.get("name")));
            l.setAmount(PER_SUBJECT);
            newLines.add(l);
        }
        if (newLines.isEmpty()) return;

        // due 30 days into the term; never less than two weeks from today
        LocalDate today = LocalDate.now();
        LocalDate due;
        try {
            due = LocalDate.parse(String.valueOf(term.get("start"))).plusDays(30);
        } catch (Exception e) {
            due = today.plusDays(30);
        }
        if (due.isBefore(today.plusDays(7))) due = today.plusDays(14);

        Invoice inv = new Invoice();
        inv.setUsername(user);
        inv.setTermId(termId);
        inv.setDescription(term.get("name") + " Tuition");
        inv.setAmount(PER_SUBJECT.multiply(BigDecimal.valueOf(newLines.size())));
        inv.setDueDate(due);
        inv.setStatus(Invoice.UPCOMING);
        inv = invoices.save(inv);
        for (InvoiceLine l : newLines) l.setInvoiceId(inv.getId());
        lines.saveAll(newLines);
        log.info("term billing: invoice {} for {} · {} · {} lines", inv.getId(), user, termId, newLines.size());
    }

    // ===================================================================== helpers

    /** Admin → every invoice; student → their own. */
    private List<Invoice> visible() {
        return CurrentUser.isAdmin()
                ? invoices.findAllByOrderByDueDateAscIdAsc()
                : invoices.findByUsernameOrderByDueDateAscIdAsc(CurrentUser.username());
    }

    /** For each student, the id of their earliest unpaid invoice that is not overdue. */
    private static Map<String, Long> firstOpenByUser(List<Invoice> list) {
        LocalDate today = LocalDate.now();
        Map<String, Long> out = new HashMap<>();
        list.stream()
                .filter(i -> !i.isPaid() && !i.getDueDate().isBefore(today))
                .sorted(Comparator.comparing(Invoice::getDueDate).thenComparing(Invoice::getId))
                .forEach(i -> out.putIfAbsent(i.getUsername(), i.getId()));
        return out;
    }

    private static String displayStatus(Invoice i, Map<String, Long> firstOpen) {
        if (i.isPaid()) return Invoice.PAID;
        if (i.getDueDate().isBefore(LocalDate.now())) return "Overdue";
        if (Invoice.PENDING.equals(i.getStatus())) return Invoice.PENDING;
        return i.getId().equals(firstOpen.get(i.getUsername())) ? Invoice.UPCOMING : Invoice.SCHEDULED;
    }

    /** Course id → course row from enrollment-service; empty when it cannot be reached. */
    private Map<String, Map<String, Object>> courses() {
        return client.get("enrollment-service", "/api/enrollment/courses", LIST, List.of()).stream()
                .filter(m -> m.get("id") != null)
                .collect(Collectors.toMap(m -> String.valueOf(m.get("id")), m -> m, (a, b) -> a));
    }

    private void validate(InvoiceInput in) {
        if (in == null) throw badRequest("body is required");
        if (blank(in.username())) throw badRequest("username is required");
        if (blank(in.termId())) throw badRequest("termId is required");
        if (blank(in.description())) throw badRequest("description is required");
        if (in.dueDate() == null) throw badRequest("dueDate is required");
        if (in.amount() != null && in.amount().signum() <= 0) throw badRequest("amount must be positive");
        if (in.status() != null && !STORED_STATUSES.contains(in.status())) {
            throw badRequest("status must be one of " + STORED_STATUSES);
        }
        if (in.lines() != null) {
            for (LineInput l : in.lines()) {
                if (l == null || blank(l.courseId()) || blank(l.description()) || l.amount() == null || l.amount().signum() <= 0) {
                    throw badRequest("every line needs courseId, description and a positive amount");
                }
            }
        }
        if (in.amount() == null && (in.lines() == null || in.lines().isEmpty())) throw badRequest("amount or lines is required");
    }

    private void apply(Invoice inv, InvoiceInput in) {
        inv.setUsername(in.username().trim());
        inv.setTermId(in.termId().trim());
        inv.setDescription(in.description().trim());
        inv.setAmount(in.amount() != null ? in.amount()
                : in.lines().stream().map(LineInput::amount).reduce(BigDecimal.ZERO, BigDecimal::add));
        inv.setDueDate(in.dueDate());
        boolean paid = Invoice.PAID.equals(in.status());
        inv.setStatus(in.status() != null ? in.status() : Invoice.UPCOMING);
        inv.setPaidOn(paid ? (in.paidOn() != null ? in.paidOn() : LocalDate.now()) : null);
        if (in.methodId() != null && !methods.existsById(in.methodId())) throw badRequest("unknown card " + in.methodId());
        inv.setMethodId(in.methodId());
    }

    private void replaceLines(Invoice inv, InvoiceInput in) {
        lines.deleteByInvoiceId(inv.getId());
        if (in.lines() == null) return;
        for (LineInput l : in.lines()) {
            InvoiceLine line = new InvoiceLine();
            line.setInvoiceId(inv.getId());
            line.setCourseId(l.courseId().trim());
            line.setDescription(l.description().trim());
            line.setAmount(l.amount());
            lines.save(line);
        }
    }

    private static void validate(CardInput in) {
        if (in == null || blank(in.brand())) throw badRequest("brand is required");
        if (in.last4() == null || !in.last4().matches("\\d{4}")) throw badRequest("last4 must be exactly 4 digits");
        if (in.expires() == null || !in.expires().matches("(0[1-9]|1[0-2])/\\d{4}")) throw badRequest("expires must look like 08/2028");
    }

    private PaymentMethod ownCard(Long id) {
        PaymentMethod card = methods.findById(id).orElseThrow(() -> new NotFoundException("card", id));
        if (!card.getUsername().equals(CurrentUser.username())) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "not your card");
        return card;
    }

    private void clearDefault(String user) {
        methods.findByUsernameOrderByIsDefaultDescIdAsc(user).forEach(m -> m.setDefault(false));
    }

    private Map<String, Object> invoiceJson(Invoice i) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", i.getId()); m.put("username", i.getUsername()); m.put("termId", i.getTermId());
        m.put("description", i.getDescription()); m.put("amount", i.getAmount()); m.put("dueDate", i.getDueDate());
        m.put("status", i.getStatus()); m.put("paidOn", i.getPaidOn()); m.put("methodId", i.getMethodId());
        List<Map<String, Object>> ls = new ArrayList<>();
        for (InvoiceLine l : lines.findByInvoiceIdOrderByIdAsc(i.getId())) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("id", l.getId()); line.put("courseId", l.getCourseId());
            line.put("description", l.getDescription()); line.put("amount", l.getAmount());
            ls.add(line);
        }
        m.put("lines", ls);
        return m;
    }

    private static Map<String, Object> methodJson(PaymentMethod p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId()); m.put("brand", p.getBrand()); m.put("last4", p.getLast4());
        m.put("expires", p.getExpires()); m.put("isDefault", p.isDefault());
        return m;
    }

    private static Map<String, Object> billingJson(BillingProfile b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", b.getName()); m.put("email", b.getEmail()); m.put("address", b.getAddress());
        return m;
    }

    private static Map<String, Object> stat(String label, String value, String sub, String color, String icon) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", label); m.put("value", value); m.put("sub", sub); m.put("color", color); m.put("icon", icon);
        return m;
    }

    private static Map<String, Object> step(String label, String date, boolean done) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", label); m.put("date", date); m.put("done", done);
        return m;
    }

    private static BigDecimal sum(List<Invoice> list) {
        return list.stream().map(Invoice::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String count(int n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }

    private static Object firstNonNull(Object a, Object b) { return a != null ? a : b; }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    private static Long toLong(Object value, String field) {
        try {
            return Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            throw badRequest(field + " must be a number");
        }
    }

    private static ResponseStatusException badRequest(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}

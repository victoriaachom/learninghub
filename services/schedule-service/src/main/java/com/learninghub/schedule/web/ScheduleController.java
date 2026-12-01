package com.learninghub.schedule.web;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import com.learninghub.schedule.service.ScheduleService;
import com.learninghub.schedule.service.ScheduleService.TermInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Timetable views and terms (schedule-service, Victoria Achom). The logic lives in {@link ScheduleService};
 * this class only maps HTTP to it. Access rules are in SecurityConfig (term writes are admin-only).
 */
@Tag(name = "Schedule", description = "Terms and timetables computed from class-session slots enriched with course facts from enrollment-service. Role-filtered: students see only enrolled classes, teachers only the classes they teach, admins everything.")
@RestController
@RequestMapping("/api/schedule")
public class ScheduleController {

    private final ScheduleService service;

    public ScheduleController(ScheduleService service) {
        this.service = service;
    }

    // ---------------------------------------------------------------- terms

    /** Ask 46: terms are owned here; every other service reads them from this endpoint. */
    @Operation(summary = "Terms", description = "The quarter terms of the academic year in quarter order with ISO dates; the current one is flagged. Read by the term picker, the admin Subjects page and every other service (enrollment, learning, assessment, payment, user).")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "[{\"id\":\"q1-2026\",\"name\":\"Q1 · Fall 2026\",\"start\":\"2026-08-24\",\"end\":\"2026-10-23\",\"current\":true,\"maxCredits\":30,\"quarter\":1,\"academicYear\":\"2026 - 2027\"},{\"id\":\"q2-2026\",\"name\":\"Q2 · Winter 2026\",\"start\":\"2026-10-26\",\"end\":\"2027-01-15\",\"current\":false,\"maxCredits\":30,\"quarter\":2,\"academicYear\":\"2026 - 2027\"}]")}))
    @GetMapping("/terms")
    public List<Map<String, Object>> termsList() {
        return service.listTerms();
    }

    @Operation(summary = "One term", description = "404 when the term does not exist.")
    @GetMapping("/terms/{id}")
    public Map<String, Object> getTerm(@PathVariable String id) {
        return service.getTerm(id);
    }

    @Operation(summary = "Create a term (admin)", description = "Body: id, name, start, end (ISO dates), current, maxCredits, quarter, academicYear. "
            + "Marking it current clears the flag on every other term. 409 when the id exists.")
    @PostMapping("/terms")
    @PreAuthorize("hasRole('admin')")
    public ResponseEntity<Map<String, Object>> createTerm(@RequestBody TermInput body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.createTerm(body));
    }

    @Operation(summary = "Update a term (admin)", description = "Same body as create; the id in the path wins.")
    @PutMapping("/terms/{id}")
    @PreAuthorize("hasRole('admin')")
    public Map<String, Object> updateTerm(@PathVariable String id, @RequestBody TermInput body) {
        return service.updateTerm(id, body);
    }

    @Operation(summary = "Delete a term (admin)", description = "204; the term's class-session slots are deleted with it.")
    @DeleteMapping("/terms/{id}")
    @PreAuthorize("hasRole('admin')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTerm(@PathVariable String id) {
        service.deleteTerm(id);
    }

    // ---------------------------------------------------------------- timetable views

    /** Weekly timetable for the week containing today. */
    @Operation(summary = "Weekly timetable", description = "Mon–Sun of the current week: hours span, blocks, mini-calendar dots and the next 4 meetings. Role-filtered: students see only enrolled classes, teachers only the classes they teach, admins everything. Subject, grade level, teacher and colour come from enrollment-service.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "{\"term\":{\"start\":\"Aug 24, 2026\",\"end\":\"Oct 23, 2026\",\"name\":\"Q1 · Fall 2026\"},\"weekLabel\":\"Sep 21 - 27, 2026\",\"days\":[{\"name\":\"Mon\",\"date\":\"Sep 21\"},{\"name\":\"Tue\",\"date\":\"Sep 22\"},{\"name\":\"Sun\",\"date\":\"Sep 27\"}],\"hours\":[\"7:00 AM\",\"8:00 AM\",\"9:00 AM\"],\"blocks\":[{\"subject\":\"AP Chemistry\",\"gradeLevel\":\"Junior\",\"color\":\"red\",\"teacher\":\"Dr Priya Patel\",\"teacherUsername\":\"ppatel\",\"days\":[\"Mon\",\"Wed\",\"Fri\"],\"start\":\"8:00 AM\",\"end\":\"9:00 AM\"}],\"miniCalendar\":{\"month\":\"September 2026\",\"selected\":27,\"highlight\":27,\"dotDays\":[1,2,3]},\"upcoming\":[{\"subject\":\"AP Chemistry\",\"when\":\"Mon, Sep 28\",\"time\":\"8:00 - 9:00 AM\",\"gradeLevel\":\"Junior\",\"teacher\":\"Dr Priya Patel\",\"teacherUsername\":\"ppatel\",\"courseId\":\"ap-chemistry\",\"color\":\"red\"}]}")}))
    @GetMapping("/week")
    public Map<String, Object> week(@Parameter(description = "Any day of the wanted week (ISO); defaults to today", example = "2026-09-30")
                                    @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return service.week(date);
    }

    /** Term overview: one bar per class across the term's months. */
    @Operation(summary = "Term overview", description = "One bar per class with % positions across the quarter term.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "{\"term\":{\"start\":\"Aug 24, 2026\",\"end\":\"Oct 23, 2026\",\"name\":\"Q1 · Fall 2026\"},\"months\":[\"August\",\"September\",\"October\"],\"bars\":[{\"subject\":\"AP Chemistry\",\"color\":\"red\",\"label\":\"Aug 24 - Oct 23, 2026\",\"startPct\":0,\"endPct\":100}]}")}))
    @GetMapping("/term")
    public Map<String, Object> term() {
        return service.term();
    }

    /** Today's class meetings (also consumed by dashboard-service). */
    @Operation(summary = "Today's classes", description = "Class meetings on the current date (also consumed by dashboard-service). detail = grade level. Empty on days without classes, e.g. weekends; the example shows a weekday.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "[{\"start\":\"8:00 AM\",\"end\":\"9:00 AM\",\"subject\":\"AP Chemistry\",\"detail\":\"Junior\",\"gradeLevel\":\"Junior\",\"color\":\"red\",\"teacher\":\"Dr Priya Patel\",\"teacherUsername\":\"ppatel\",\"courseId\":\"ap-chemistry\"}]")}))
    @GetMapping("/today")
    public List<Map<String, Object>> today(@Parameter(description = "Date to show (ISO); defaults to today", example = "2026-09-30")
                                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return service.today(date);
    }

    /** Month grid for the calendar view: /api/schedule/month?year=2026&month=9 (defaults to the current month). */
    @Operation(summary = "Month grid", description = "Calendar data for a month (defaults to the current month): first weekday (0 = Sunday), day count, today, per-day class entries.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "{\"month\":\"September 2026\",\"year\":2026,\"monthNumber\":9,\"firstDow\":2,\"days\":30,\"today\":27,\"classes\":[{\"day\":1,\"subject\":\"AP Physics 2\",\"color\":\"purple\",\"start\":\"9:00 AM\",\"end\":\"10:00 AM\",\"gradeLevel\":\"Junior\"}]}")}))
    @Parameter(name = "year", example = "2026") @Parameter(name = "month", example = "9")
    @GetMapping("/month")
    public Map<String, Object> month(@RequestParam(required = false) Integer year, @RequestParam(required = false) Integer month) {
        return service.month(year, month);
    }
}

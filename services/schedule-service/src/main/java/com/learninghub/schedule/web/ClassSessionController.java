package com.learninghub.schedule.web;

import java.util.List;
import java.util.Map;

import com.learninghub.schedule.service.ScheduleService;
import com.learninghub.schedule.service.ScheduleService.SlotInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The time slot of every course (schedule-service, Victoria Achom). Reads are open to every role;
 * every write is admin-only (SecurityConfig). Logic lives in {@link ScheduleService}.
 */
@Tag(name = "Class sessions", description = "The time slot of every course (term, days, hour). Read by enrollment-service; written by the admin Subjects page.")
@RestController
@RequestMapping("/api/schedule/sessions")
public class ClassSessionController {

    private final ScheduleService service;

    public ClassSessionController(ScheduleService service) {
        this.service = service;
    }

    @Operation(summary = "Class-session slots", description = "Every course's slot across all terms: courseId, termId, days, startTime/endTime (HH:mm), start/end (display), startDate/endDate (ISO). Read by enrollment-service to show days and times on the catalog, My classes, roster and Subjects pages.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "[{\"courseId\":\"ap-chemistry\",\"termId\":\"q1-2026\",\"days\":[\"Mon\",\"Wed\",\"Fri\"],\"startTime\":\"08:00\",\"endTime\":\"09:00\",\"start\":\"8:00 AM\",\"end\":\"9:00 AM\",\"startDate\":\"2026-08-24\",\"endDate\":\"2026-10-23\"}]")}))
    @GetMapping
    public List<Map<String, Object>> list() {
        return service.listSessions();
    }

    @Operation(summary = "One slot", description = "404 when the slot does not exist.")
    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable Long id) {
        return service.getSession(id);
    }

    @Operation(summary = "Upsert the slot of a course (admin)", description = "Creates or updates the single slot for a course id: termId, 1–7 days of Mon–Sun, startTime on the hour; endTime defaults to startTime + 1 h and anything else is rejected; startDate/endDate default to the term's dates. Called by the admin Subjects page after the course is saved in enrollment-service.")
    @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = "application/json", examples = {@ExampleObject(name = "example", value = "{\"courseId\":\"ap-chemistry\",\"termId\":\"q1-2026\",\"days\":[\"Mon\",\"Wed\",\"Fri\"],\"startTime\":\"08:00\",\"endTime\":\"09:00\",\"start\":\"8:00 AM\",\"end\":\"9:00 AM\",\"startDate\":\"2026-08-24\",\"endDate\":\"2026-10-23\"}")}))
    @ApiResponse(responseCode = "400", description = "Validation error", content = @Content)
    @PutMapping("/by-course/{courseId}")
    @PreAuthorize("hasRole('admin')")
    public Map<String, Object> upsertByCourse(@PathVariable String courseId, @RequestBody SlotInput body) {
        return service.upsertByCourse(courseId, body);
    }

    @Operation(summary = "Delete the slot of a course (admin)", description = "204 when removed, 404 when no slot exists for the course. Called by the admin Subjects page after the course is deleted in enrollment-service.")
    @ApiResponse(responseCode = "204", description = "Deleted", content = @Content)
    @DeleteMapping("/by-course/{courseId}")
    @PreAuthorize("hasRole('admin')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteByCourse(@PathVariable String courseId) {
        service.deleteByCourse(courseId);
    }

    @Operation(summary = "Create a slot (admin)", description = "Body: courseId, termId (default: current term), days, startTime, "
            + "endTime (default: start + 1 h; anything else is 400), optional startDate/endDate. 409 when the course already has a slot.")
    @PostMapping
    @PreAuthorize("hasRole('admin')")
    public ResponseEntity<Map<String, Object>> create(@RequestBody SlotInput body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.createSession(body));
    }

    @Operation(summary = "Update a slot (admin)", description = "Same rules as create; the slot keeps its course.")
    @PutMapping("/{id}")
    @PreAuthorize("hasRole('admin')")
    public Map<String, Object> update(@PathVariable Long id, @RequestBody SlotInput body) {
        return service.updateSession(id, body);
    }

    @Operation(summary = "Delete a slot (admin)", description = "204 when removed, 404 when it does not exist.")
    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('admin')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        service.deleteSession(id);
    }
}

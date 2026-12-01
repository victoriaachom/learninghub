package com.learninghub.schedule.service;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.learninghub.schedule.common.CourseCatalog;
import com.learninghub.schedule.common.CourseCatalog.Course;
import com.learninghub.schedule.common.CurrentUser;
import com.learninghub.schedule.common.Fmt;
import com.learninghub.schedule.common.NotFoundException;
import com.learninghub.schedule.domain.ClassSession;
import com.learninghub.schedule.domain.Term;
import com.learninghub.schedule.repo.ClassSessionRepository;
import com.learninghub.schedule.repo.TermRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Business logic for schedule-service (Victoria Achom).
 *
 * <p>Schedule owns two things: <b>terms</b> (the quarters, read by every other service through
 * GET /api/schedule/terms) and the <b>slot</b> of each course (term, weekdays, start/end time).
 * Course facts shown on a timetable (subject, grade level, teacher, colour) belong to
 * enrollment-service and are looked up per request; nothing is copied here.
 *
 * <p>Timetables are computed, never stored: a slot meets on a date when the weekday is in its
 * {@code days} and the date is inside the slot's dates (or its term's dates when the slot has none).
 *
 * <p>Who sees what: admin → every slot; teacher → the courses they teach; student → the courses
 * they are enrolled in. When enrollment-service cannot be reached a student or teacher gets an
 * empty timetable (fail closed) and an admin sees the slots by course id.
 *
 * <p>Response formats are the team API contract the front end and the other services rely on.
 */
@Slf4j
@Service
@Transactional(readOnly = true)
public class ScheduleService {

    static final List<String> WEEKDAYS = List.of("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun");

    private final TermRepository terms;
    private final ClassSessionRepository sessions;
    private final CourseCatalog catalog;

    public ScheduleService(TermRepository terms, ClassSessionRepository sessions, CourseCatalog catalog) {
        this.terms = terms;
        this.sessions = sessions;
        this.catalog = catalog;
    }

    /** A slot joined (in memory) with its course from enrollment-service. */
    record Row(ClassSession s, Course c) {
        String subject() { return c.name(); }
        String gradeLevel() { return c.gradeLevelName() == null ? "" : c.gradeLevelName(); }
        String color() { return c.color(); }
        String teacher() { return c.teacher(); }
        String teacherUsername() { return c.teacherUsername(); }
    }

    // ===================================================================== timetable views

    /** Class meetings on {@code date} (default today); the optional date lets a demo show a past or future weekday. */
    public List<Map<String, Object>> today(LocalDate date) {
        LocalDate d = date != null ? date : LocalDate.now();
        Term t = date != null ? termFor(date) : currentTerm();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Row r : visible(t)) {
            ClassSession s = r.s();
            if (!meets(s, t, d)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("start", Fmt.time(s.getStartTime())); m.put("end", Fmt.time(s.getEndTime()));
            m.put("subject", r.subject()); m.put("detail", r.gradeLevel()); m.put("gradeLevel", r.gradeLevel());
            m.put("color", r.color()); m.put("teacher", r.teacher()); m.put("teacherUsername", r.teacherUsername());
            m.put("courseId", s.getCourseId());
            out.add(m);
        }
        return out;
    }

    /** Mon–Sun of the week containing {@code date} (default today). */
    public Map<String, Object> week(LocalDate date) {
        LocalDate ref = date != null ? date : LocalDate.now();
        Term t = date != null ? termFor(date) : currentTerm();
        List<Row> list = visible(t);
        LocalDate mon = ref.with(DayOfWeek.MONDAY);
        LocalDate sun = mon.plusDays(6);

        List<Map<String, Object>> days = new ArrayList<>();
        for (LocalDate d = mon; !d.isAfter(sun); d = d.plusDays(1)) {
            days.add(Map.of("name", dow(d), "date", Fmt.dateShort(d)));
        }
        String weekLabel = mon.getMonth() == sun.getMonth()
                ? Fmt.dateShort(mon) + " - " + sun.getDayOfMonth() + ", " + sun.getYear()
                : Fmt.dateShort(mon) + " - " + Fmt.dateShort(sun) + ", " + sun.getYear();

        // hour rows: one before the earliest class through the end of the latest one
        LocalTime first = list.stream().map(r -> r.s().getStartTime()).min(Comparator.naturalOrder()).orElse(LocalTime.of(9, 0));
        LocalTime last = list.stream().map(r -> r.s().getEndTime()).max(Comparator.naturalOrder()).orElse(LocalTime.of(16, 0));
        List<String> hours = new ArrayList<>();
        for (LocalTime h = first.minusHours(1).withMinute(0); !h.isAfter(last); h = h.plusHours(1)) hours.add(Fmt.time(h));

        List<Map<String, Object>> blocks = new ArrayList<>();
        for (Row r : list) {
            ClassSession s = r.s();
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("subject", r.subject()); b.put("gradeLevel", r.gradeLevel()); b.put("color", r.color());
            b.put("teacher", r.teacher()); b.put("teacherUsername", r.teacherUsername()); b.put("days", s.getDays());
            b.put("start", Fmt.time(s.getStartTime())); b.put("end", Fmt.time(s.getEndTime()));
            b.put("courseId", s.getCourseId());
            blocks.add(b);
        }

        YearMonth ym = YearMonth.from(ref);
        List<Integer> dotDays = new ArrayList<>();
        for (int d = 1; d <= ym.lengthOfMonth(); d++) {
            LocalDate day = ym.atDay(d);
            if (list.stream().anyMatch(r -> meets(r.s(), t, day))) dotDays.add(d);
        }
        Map<String, Object> mini = new LinkedHashMap<>();
        mini.put("month", Fmt.monthYear(ref)); mini.put("selected", ref.getDayOfMonth());
        mini.put("highlight", ref.getDayOfMonth()); mini.put("dotDays", dotDays);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("term", termJson(t)); out.put("weekLabel", weekLabel); out.put("days", days); out.put("hours", hours);
        out.put("blocks", blocks); out.put("miniCalendar", mini); out.put("upcoming", upcoming(list, t, ref, 4));
        return out;
    }

    /** One bar per class across the current term, with % positions. */
    public Map<String, Object> term() {
        Term t = currentTerm();
        List<String> months = new ArrayList<>();
        for (YearMonth m = YearMonth.from(t.getStartDate()); !m.isAfter(YearMonth.from(t.getEndDate())); m = m.plusMonths(1)) {
            months.add(m.getMonth().getDisplayName(TextStyle.FULL, Locale.US));
        }
        long span = Math.max(1, ChronoUnit.DAYS.between(t.getStartDate(), t.getEndDate()));
        List<Map<String, Object>> bars = new ArrayList<>();
        for (Row r : visible(t)) {
            LocalDate a = max(start(r.s(), t), t.getStartDate());
            LocalDate b = min(end(r.s(), t), t.getEndDate());
            Map<String, Object> bar = new LinkedHashMap<>();
            bar.put("subject", r.subject()); bar.put("color", r.color());
            bar.put("label", Fmt.dateShort(a) + " - " + Fmt.date(b));
            bar.put("startPct", Math.round(100.0 * ChronoUnit.DAYS.between(t.getStartDate(), a) / span));
            bar.put("endPct", Math.round(100.0 * ChronoUnit.DAYS.between(t.getStartDate(), b) / span));
            bar.put("courseId", r.s().getCourseId());
            bars.add(bar);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("term", termJson(t)); out.put("months", months); out.put("bars", bars);
        return out;
    }

    /** Month grid for the calendar view (defaults to the current month); shows the classes of every term the month overlaps. */
    public Map<String, Object> month(Integer year, Integer month) {
        LocalDate today = LocalDate.now();
        YearMonth ym;
        try {
            ym = YearMonth.of(year != null ? year : today.getYear(), month != null ? month : today.getMonthValue());
        } catch (DateTimeException e) {
            throw badRequest("month must be 1-12");
        }
        LocalDate first = ym.atDay(1), lastDay = ym.atEndOfMonth();
        List<Term> overlapping = terms.findAllByOrderByQuarterAscStartDateAsc().stream()
                .filter(t -> !t.getEndDate().isBefore(first) && !t.getStartDate().isAfter(lastDay))
                .toList();
        if (overlapping.isEmpty()) overlapping = List.of(currentTerm());
        Map<Term, List<Row>> byTerm = new LinkedHashMap<>();
        for (Term t : overlapping) byTerm.put(t, visible(t));
        List<Map<String, Object>> entries = new ArrayList<>();
        for (int d = 1; d <= ym.lengthOfMonth(); d++) {
            LocalDate date = ym.atDay(d);
            for (Map.Entry<Term, List<Row>> e : byTerm.entrySet()) for (Row r : e.getValue()) {
                ClassSession s = r.s();
                if (!meets(s, e.getKey(), date)) continue;
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("day", d); entry.put("subject", r.subject()); entry.put("color", r.color());
                entry.put("start", Fmt.time(s.getStartTime())); entry.put("end", Fmt.time(s.getEndTime()));
                entry.put("gradeLevel", r.gradeLevel()); entry.put("courseId", s.getCourseId());
                entries.add(entry);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("month", ym.getMonth().getDisplayName(TextStyle.FULL, Locale.US) + " " + ym.getYear());
        out.put("year", ym.getYear()); out.put("monthNumber", ym.getMonthValue());
        out.put("firstDow", ym.atDay(1).getDayOfWeek().getValue() % 7);   // Sun = 0 … Sat = 6
        out.put("days", ym.lengthOfMonth());
        out.put("today", YearMonth.from(today).equals(ym) ? today.getDayOfMonth() : null);
        out.put("classes", entries);
        return out;
    }

    // ===================================================================== terms

    /** Every term in quarter order; read by every other service for the current term. */
    public List<Map<String, Object>> listTerms() {
        return terms.findAllByOrderByQuarterAscStartDateAsc().stream().map(ScheduleService::termRow).toList();
    }

    public Map<String, Object> getTerm(String id) {
        return termRow(findTerm(id));
    }

    @Transactional
    public Map<String, Object> createTerm(TermInput in) {
        if (in.id() == null || in.id().isBlank()) throw badRequest("id is required");
        if (terms.existsById(in.id())) throw new ResponseStatusException(HttpStatus.CONFLICT, "term " + in.id() + " already exists");
        Term t = new Term();
        t.setId(in.id().trim());
        apply(t, in);
        return termRow(saveTerm(t));
    }

    @Transactional
    public Map<String, Object> updateTerm(String id, TermInput in) {
        Term t = findTerm(id);
        apply(t, in);
        return termRow(saveTerm(t));
    }

    @Transactional
    public void deleteTerm(String id) {
        terms.delete(findTerm(id));   // the database cascades to the term's slots
    }

    /** Body of POST/PUT /terms. Accepts the response names (start, end, current) and the column-style ones. */
    public record TermInput(String id, String name,
                            @JsonAlias("startDate") LocalDate start,
                            @JsonAlias("endDate") LocalDate end,
                            @JsonAlias("isCurrent") Boolean current,
                            Integer maxCredits, Integer quarter, String academicYear) {}

    // ===================================================================== class-session slots

    /** Every slot across all terms, for every role: enrollment-service reads it to add class times to its catalogue. */
    public List<Map<String, Object>> listSessions() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ClassSession s : sessions.findAllByOrderByTermIdAscStartTimeAscCourseIdAsc()) out.add(slotJson(s));
        return out;
    }

    public Map<String, Object> getSession(Long id) {
        return slotJson(sessions.findById(id).orElseThrow(() -> new NotFoundException("session", id)));
    }

    /** Create or update the single slot of a course (sent by the admin Subjects page). */
    @Transactional
    public Map<String, Object> upsertByCourse(String courseId, SlotInput in) {
        ClassSession s = sessions.findFirstByCourseId(courseId).orElseGet(ClassSession::new);
        applySlot(s, courseId, in);
        return slotJson(sessions.save(s));
    }

    @Transactional
    public void deleteByCourse(String courseId) {
        ClassSession s = sessions.findFirstByCourseId(courseId)
                .orElseThrow(() -> new NotFoundException("session for course", courseId));
        sessions.delete(s);
    }

    @Transactional
    public Map<String, Object> createSession(SlotInput in) {
        if (in.courseId() == null || in.courseId().isBlank()) throw badRequest("courseId is required");
        if (sessions.findFirstByCourseId(in.courseId()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "course " + in.courseId() + " already has a slot");
        }
        ClassSession s = new ClassSession();
        applySlot(s, in.courseId().trim(), in);
        return slotJson(sessions.save(s));
    }

    @Transactional
    public Map<String, Object> updateSession(Long id, SlotInput in) {
        ClassSession s = sessions.findById(id).orElseThrow(() -> new NotFoundException("session", id));
        applySlot(s, s.getCourseId(), in);   // a slot keeps its course; move a course with PUT /by-course
        return slotJson(sessions.save(s));
    }

    @Transactional
    public void deleteSession(Long id) {
        if (!sessions.existsById(id)) throw new NotFoundException("session", id);
        sessions.deleteById(id);
    }

    /**
     * Body of the slot writes: slot only. termId defaults to the current term, endTime to startTime + 1 h;
     * startDate/endDate are optional (empty = the term's dates). Course facts are not accepted here.
     */
    public record SlotInput(String courseId, String termId, List<String> days, String startTime, String endTime,
                            LocalDate startDate, LocalDate endDate) {}

    // ===================================================================== helpers

    /**
     * Slots of {@code t} the caller may see, each with its course. Admin → all; teacher → the courses they
     * teach; student → the courses they are enrolled in. Fails closed for students and teachers when
     * enrollment-service cannot be reached.
     */
    private List<Row> visible(Term t) {
        List<ClassSession> all = sessions.findByTermIdOrderByStartTimeAscCourseIdAsc(t.getId());
        Map<String, Course> courses = catalog.courses();
        if (courses == null) {
            if (!CurrentUser.isAdmin()) return List.of();
            return all.stream().map(s -> new Row(s, Course.unknown(s.getCourseId()))).toList();
        }
        List<Row> rows = new ArrayList<>();
        for (ClassSession s : all) rows.add(new Row(s, courses.getOrDefault(s.getCourseId(), Course.unknown(s.getCourseId()))));
        rows.sort(Comparator.comparing((Row r) -> r.s().getStartTime()).thenComparing(Row::subject, String.CASE_INSENSITIVE_ORDER));
        if (CurrentUser.isAdmin()) return rows;
        if (CurrentUser.isTeacher()) {
            String me = CurrentUser.username();
            return rows.stream().filter(r -> me.equals(r.teacherUsername())).toList();
        }
        Set<String> enrolled = catalog.enrolledCourseIds();
        if (enrolled == null) return List.of();
        return rows.stream().filter(r -> enrolled.contains(r.s().getCourseId())).toList();
    }

    /** The term flagged current (the team-wide definition of "current"). */
    private Term currentTerm() {
        return terms.findFirstByCurrentTrue().orElseThrow(() -> new NotFoundException("current term", "-"));
    }

    /** The term containing {@code day}, else the current one (used when a caller asks for a specific date). */
    private Term termFor(LocalDate day) {
        Optional<Term> containing = terms.findAllByOrderByQuarterAscStartDateAsc().stream()
                .filter(t -> !day.isBefore(t.getStartDate()) && !day.isAfter(t.getEndDate()))
                .findFirst();
        return containing.orElseGet(this::currentTerm);
    }

    private Term findTerm(String id) {
        return terms.findById(id).orElseThrow(() -> new NotFoundException("term", id));
    }

    private static LocalDate start(ClassSession s, Term t) { return s.getStartDate() != null ? s.getStartDate() : t.getStartDate(); }
    private static LocalDate end(ClassSession s, Term t) { return s.getEndDate() != null ? s.getEndDate() : t.getEndDate(); }

    static boolean meets(ClassSession s, Term t, LocalDate d) {
        return s.getDays().contains(dow(d)) && !d.isBefore(start(s, t)) && !d.isAfter(end(s, t));
    }

    /** The next {@code limit} meetings from {@code from}, skipping any that already started. */
    private List<Map<String, Object>> upcoming(List<Row> list, Term t, LocalDate from, int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        outer:
        for (LocalDate d = from; !d.isAfter(from.plusDays(14)); d = d.plusDays(1)) {
            for (Row r : list) {
                ClassSession s = r.s();
                if (!meets(s, t, d) || !d.atTime(s.getStartTime()).isAfter(now)) continue;
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("subject", r.subject()); u.put("when", Fmt.dowShort(d));
                u.put("time", Fmt.timeRangeCompact(s.getStartTime(), s.getEndTime()));
                u.put("gradeLevel", r.gradeLevel()); u.put("teacher", r.teacher()); u.put("teacherUsername", r.teacherUsername());
                u.put("courseId", s.getCourseId()); u.put("color", r.color());
                out.add(u);
                if (out.size() == limit) break outer;
            }
        }
        return out;
    }

    private void applySlot(ClassSession s, String courseId, SlotInput in) {
        if (in == null || in.days() == null || in.days().isEmpty()) throw badRequest("days is required (Mon-Sun)");
        if (in.startTime() == null || in.startTime().isBlank()) throw badRequest("startTime is required, e.g. 08:00");
        Term t = in.termId() == null || in.termId().isBlank()
                ? currentTerm()
                : terms.findById(in.termId()).orElseThrow(() -> badRequest("unknown termId " + in.termId()));

        List<String> days = new ArrayList<>();
        for (String raw : in.days()) {
            String d = raw == null ? "" : raw.trim();
            String match = WEEKDAYS.stream().filter(w -> w.equalsIgnoreCase(d)).findFirst()
                    .orElseThrow(() -> badRequest("days must be Mon-Sun, got '" + raw + "'"));
            if (!days.contains(match)) days.add(match);
        }
        days.sort(Comparator.comparingInt(WEEKDAYS::indexOf));

        LocalTime start = parseTime(in.startTime(), "startTime");
        LocalTime end = in.endTime() == null || in.endTime().isBlank() ? start.plusHours(1) : parseTime(in.endTime(), "endTime");
        if (!end.equals(start.plusHours(1))) throw badRequest("classes are exactly one hour: endTime must be startTime + 1 hour");
        if (in.startDate() != null && in.endDate() != null && in.endDate().isBefore(in.startDate())) {
            throw badRequest("endDate is before startDate");
        }

        s.setCourseId(courseId);
        s.setTermId(t.getId());
        s.setDays(days);
        s.setStartTime(start);
        s.setEndTime(end);
        s.setStartDate(in.startDate());
        s.setEndDate(in.endDate());
    }

    private void apply(Term t, TermInput in) {
        if (in.name() == null || in.name().isBlank()) throw badRequest("name is required");
        if (in.start() == null || in.end() == null) throw badRequest("start and end dates are required");
        if (in.end().isBefore(in.start())) throw badRequest("end is before start");
        t.setName(in.name());
        t.setStartDate(in.start());
        t.setEndDate(in.end());
        t.setCurrent(Boolean.TRUE.equals(in.current()));
        t.setMaxCredits(in.maxCredits() != null ? in.maxCredits() : 30);
        t.setQuarter(in.quarter());
        t.setAcademicYear(in.academicYear());
    }

    /** Only one term can be current at a time. */
    private Term saveTerm(Term t) {
        if (t.isCurrent()) {
            terms.findAll().stream().filter(o -> !o.getId().equals(t.getId())).forEach(o -> o.setCurrent(false));
        }
        return terms.save(t);
    }

    /** A slot as served by /sessions; empty dates are shown as the term's dates. */
    private Map<String, Object> slotJson(ClassSession s) {
        Term t = terms.findById(s.getTermId()).orElse(null);
        LocalDate a = s.getStartDate() != null ? s.getStartDate() : t == null ? null : t.getStartDate();
        LocalDate b = s.getEndDate() != null ? s.getEndDate() : t == null ? null : t.getEndDate();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("courseId", s.getCourseId()); m.put("termId", s.getTermId()); m.put("days", s.getDays());
        m.put("startTime", s.getStartTime().toString()); m.put("endTime", s.getEndTime().toString());
        m.put("start", Fmt.time(s.getStartTime())); m.put("end", Fmt.time(s.getEndTime()));
        m.put("startDate", a == null ? null : a.toString());
        m.put("endDate", b == null ? null : b.toString());
        return m;
    }

    /** A term as served by /terms (team contract: start/end ISO dates, current flag). */
    private static Map<String, Object> termRow(Term t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId()); m.put("name", t.getName());
        m.put("start", t.getStartDate().toString()); m.put("end", t.getEndDate().toString());
        m.put("current", t.isCurrent()); m.put("maxCredits", t.getMaxCredits());
        m.put("quarter", t.getQuarter()); m.put("academicYear", t.getAcademicYear());
        return m;
    }

    private static Map<String, Object> termJson(Term t) {
        return Map.of("name", t.getName(), "start", Fmt.date(t.getStartDate()), "end", Fmt.date(t.getEndDate()));
    }

    private static String dow(LocalDate d) { return d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.US); }

    private static LocalTime parseTime(String value, String field) {
        try {
            return LocalTime.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw badRequest(field + " must look like 08:00");
        }
    }

    private static LocalDate max(LocalDate a, LocalDate b) { return a.isAfter(b) ? a : b; }
    private static LocalDate min(LocalDate a, LocalDate b) { return a.isBefore(b) ? a : b; }

    private static ResponseStatusException badRequest(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}

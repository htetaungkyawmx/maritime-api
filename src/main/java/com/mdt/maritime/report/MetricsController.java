package com.mdt.maritime.report;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The challenge's key metrics: processing time, and false alarms per image type. */
@RestController
@RequestMapping("/api/v1/metrics")
@RequiredArgsConstructor
class MetricsController {

    private final JdbcClient jdbc;

    record Processing(long jobs, Double averageMs, Double p95Ms) {
    }

    /** falseAlarmRate = rejected / (confirmed + rejected), or null until an operator has reviewed something. */
    record SensorStats(String sensor, long detections, long confirmed, long rejected, Double falseAlarmRate) {
    }

    record Metrics(Processing processing, List<SensorStats> bySensor) {
    }

    @GetMapping
    Metrics metrics() {
        Processing processing = jdbc.sql("""
                select count(*) as jobs, avg(ms) as average_ms,
                       percentile_cont(0.95) within group (order by ms) as p95_ms
                from (select cast(extract(epoch from finished_at - started_at) * 1000 as double precision) as ms
                      from job where status = 'SUCCEEDED') t
                """).query((rs, n) -> new Processing(rs.getLong("jobs"),
                rs.getObject("average_ms", Double.class), rs.getObject("p95_ms", Double.class))).single();

        List<SensorStats> bySensor = jdbc.sql("""
                select i.sensor, count(*) as total,
                       count(*) filter (where d.status = 'CONFIRMED') as confirmed,
                       count(*) filter (where d.status = 'REJECTED') as rejected
                from detection d join satellite_image i on i.id = d.image_id
                group by i.sensor order by i.sensor
                """).query((rs, n) -> {
            long confirmed = rs.getLong("confirmed");
            long rejected = rs.getLong("rejected");
            long reviewed = confirmed + rejected;
            return new SensorStats(rs.getString("sensor"), rs.getLong("total"), confirmed, rejected,
                    reviewed == 0 ? null : (double) rejected / reviewed);
        }).list();
        return new Metrics(processing, bySensor);
    }
}

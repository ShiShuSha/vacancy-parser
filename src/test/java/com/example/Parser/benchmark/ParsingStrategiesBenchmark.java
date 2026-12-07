package com.example.Parser.benchmark;

import com.example.Parser.model.Vacancy;
import com.example.Parser.parser.HabrVacancyParser;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/**
 * Сравнивает три способа обработки набора HTML-страниц:
 * обычный for, последовательный Stream и parallelStream.
 *
 * <p>Каждый вариант делает одну и ту же работу: разбирает {@code pages}
 * страниц через {@link HabrVacancyParser} и возвращает список вакансий.
 * JMH сам прогревает код и измеряет среднее время одной операции.</p>
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 2, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
@State(Scope.Benchmark)
public class ParsingStrategiesBenchmark {

    @Param({"8", "32", "128"})
    private int pages;

    private String html;
    private List<String> urls;
    private HabrVacancyParser parser;

    @Setup(Level.Trial)
    public void setUp() {
        parser = new HabrVacancyParser();
        html = loadFixture();
        urls = new ArrayList<>(pages);

        for (int i = 0; i < pages; i++) {
            urls.add("https://career.habr.com/vacancies/" + (1_000_000 + i));
        }
    }

    @Benchmark
    public List<Vacancy> parseWithFor() {
        List<Vacancy> vacancies = new ArrayList<>(pages);

        for (int i = 0; i < pages; i++) {
            vacancies.add(parser.parse(html, urls.get(i)));
        }

        return vacancies;
    }

    @Benchmark
    public List<Vacancy> parseWithStream() {
        return IntStream.range(0, pages)
                .mapToObj(i -> parser.parse(html, urls.get(i)))
                .toList();
    }

    @Benchmark
    public List<Vacancy> parseWithParallelStream() {
        return IntStream.range(0, pages)
                .parallel()
                .mapToObj(i -> parser.parse(html, urls.get(i)))
                .toList();
    }

    private String loadFixture() {
        try (InputStream input = ParsingStrategiesBenchmark.class
                .getResourceAsStream("/benchmark/habr-vacancy.html")) {
            if (input == null) {
                throw new IllegalStateException(
                        "Не найден benchmark/habr-vacancy.html в test resources"
                );
            }

            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("Не удалось прочитать HTML-фикстуру", exception);
        }
    }
}

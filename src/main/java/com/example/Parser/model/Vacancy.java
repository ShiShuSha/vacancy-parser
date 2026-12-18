package com.example.Parser.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Entity
@Table(
        name = "vacancies",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_vacancy_url",
                columnNames = "url"
        ),
        indexes = {
                @Index(name = "idx_vacancy_city", columnList = "city"),
                @Index(name = "idx_vacancy_company", columnList = "company"),
                @Index(name = "idx_vacancy_title", columnList = "title"),
                @Index(name = "idx_vacancy_publication_date", columnList = "publication_date"),
                @Index(name = "idx_vacancy_salary_value", columnList = "salary_value")
        }
)
public class Vacancy {

    private static final Pattern SALARY_NUMBER = Pattern.compile("\\d[\\d\\s]*");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = 500)
    private String title;

    @Column(length = 500)
    private String company;

    @Column(length = 500)
    private String salary;

    @Column(length = 10_000)
    private String requirements;

    @Column(length = 500)
    private String city;

    @Column(length = 100, name = "publication_date")
    private String publicationDate;

    @Column(nullable = false, length = 1000)
    private String url;

    /**
     * Числовое значение зарплаты для сортировки и индекса в БД.
     * Не сериализуется в JSON, чтобы контракт API не менялся.
     */
    @Column(name = "salary_value")
    private Long salaryValue;

    public Vacancy() {
    }

    public Vacancy(
            String title,
            String company,
            String salary,
            String requirements,
            String city,
            String publicationDate,
            String url
    ) {
        this.title = title;
        this.company = company;
        this.salary = salary;
        this.salaryValue = extractSalaryValue(salary);
        this.requirements = requirements;
        this.city = city;
        this.publicationDate = publicationDate;
        this.url = url;
    }

    public Long getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getCompany() {
        return company;
    }

    public String getSalary() {
        return salary;
    }

    @JsonIgnore
    public Long getSalaryValue() {
        return salaryValue;
    }

    public String getRequirements() {
        return requirements;
    }

    public String getCity() {
        return city;
    }

    public String getPublicationDate() {
        return publicationDate;
    }

    public String getUrl() {
        return url;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public void setCompany(String company) {
        this.company = company;
    }

    public void setSalary(String salary) {
        this.salary = salary;
        this.salaryValue = extractSalaryValue(salary);
    }

    public void setRequirements(String requirements) {
        this.requirements = requirements;
    }

    public void setCity(String city) {
        this.city = city;
    }

    public void setPublicationDate(String publicationDate) {
        this.publicationDate = publicationDate;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    @PrePersist
    @PreUpdate
    private void refreshSalaryValue() {
        this.salaryValue = extractSalaryValue(this.salary);
    }

    /**
     * Повторяет прежний алгоритм сортировки по зарплате: берёт первое
     * число из строки (например, «от 150 000 до 250 000 ₽» -> 150000).
     */
    public static Long extractSalaryValue(String salary) {
        if (salary == null || salary.isBlank()) {
            return null;
        }

        Matcher matcher = SALARY_NUMBER.matcher(salary);

        if (!matcher.find()) {
            return null;
        }

        String matched = matcher.group();
        StringBuilder digits = new StringBuilder(matched.length());

        for (int index = 0; index < matched.length(); index++) {
            char current = matched.charAt(index);

            if (current >= '0' && current <= '9') {
                digits.append(current);
            }
        }

        try {
            return Long.parseLong(digits.toString());
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    @Override
    public String toString() {
        return "Vacancy{" +
                "id=" + id +
                ", title='" + title + '\'' +
                ", company='" + company + '\'' +
                ", salary='" + salary + '\'' +
                ", city='" + city + '\'' +
                ", publicationDate='" + publicationDate + '\'' +
                ", url='" + url + '\'' +
                '}';
    }
}

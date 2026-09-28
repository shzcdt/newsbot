package ru.whattrump.newsbot.store;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** Свежая новость из источника (до рерайта) */
@Entity
@Table(name = "news")
@Getter
@Setter
@NoArgsConstructor
public class News {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String source;

    @Column(length = 1024)
    private String title;

    @Column(length = 20000)
    private String text;

    @Column(unique = true)
    private String url;

    private String imageUrl;

    /** UTC */
    private LocalDateTime publishedAt;

    private String hash;

    /** Вектор bge-m3, если включены эмбеддинги */
    @Column(length = 10000)
    private byte[] embedding;

    /** new | duplicate | rewritten | sent | published | rejected */
    @Column(length = 16)
    private String status;

    private LocalDateTime createdAt;
}

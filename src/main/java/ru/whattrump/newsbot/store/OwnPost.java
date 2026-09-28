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

/** Наш опубликованный пост — для дедупа и дайджеста */
@Entity
@Table(name = "own_posts")
@Getter
@Setter
@NoArgsConstructor
public class OwnPost {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true)
    private Long messageId;

    @Column(length = 1024)
    private String title;

    @Column(length = 5000)
    private String text;

    private String url;

    /** UTC */
    private LocalDateTime publishedAt;

    private String hash;

    @Column(length = 10000)
    private byte[] embedding;

    private LocalDateTime createdAt;
}

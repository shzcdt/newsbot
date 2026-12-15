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

/** Черновик поста: жизненный цикл new → sent → published | rejected */
@Entity
@Table(name = "drafts")
@Getter
@Setter
@NoArgsConstructor
public class Draft {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long newsId;

    @Column(length = 5000)
    private String text;

    private String imageUrl;

    /** Мем-видео к посту (локальный файл, найден yt-dlp) */
    private String videoPath;

    @Column(length = 16)
    private String status;

    private Long tgMessageId;

    private Long channelMessageId;

    private LocalDateTime createdAt;
}

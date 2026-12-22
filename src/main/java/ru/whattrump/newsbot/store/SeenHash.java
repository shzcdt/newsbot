package ru.whattrump.newsbot.store;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** Глобальная память «что уже видели» — живёт дольше news (окно дедупа ≠ TTL хранения) */
@Entity
@Table(name = "seen_hashes")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class SeenHash {

    @Id
    @Column(length = 64)
    private String hash;

    private LocalDateTime firstSeenAt;
}

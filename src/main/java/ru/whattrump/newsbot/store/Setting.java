package ru.whattrump.newsbot.store;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** Рантайм-настройка (пауза, оверраиды из панели): name → value */
@Entity
@Table(name = "settings")
@Getter
@Setter
@NoArgsConstructor
public class Setting {

    @Id
    private String name;

    private String value;

    private LocalDateTime updatedAt;
}

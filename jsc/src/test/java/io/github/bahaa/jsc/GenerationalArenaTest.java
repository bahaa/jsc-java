package io.github.bahaa.jsc;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GenerationalArenaTest {

    @Test
    void testGenerationalArena() {
        final var arena = new GenerationalArena<String>(2);

        final var one = arena.put("one");
        final var two = arena.put("two");

        assertThat(one).isNotZero();
        assertThat(two).isNotZero();

        assertThat(arena.get(one))
                .isEqualTo("one");
        assertThat(arena.get(two))
                .isEqualTo("two");

        final var three = arena.put("three");
        final var four = arena.put("four");

        assertThat(three).isNotZero();
        assertThat(four).isNotZero();

        assertThat(arena.get(three))
                .isEqualTo("three");
        assertThat(arena.get(four))
                .isEqualTo("four");

        final var five = arena.put("five");
        arena.remove(four);
        final var six = arena.put("six");

        assertThat(five).isNotZero();
        assertThat(arena.get(five))
                .isEqualTo("five");
        assertThat(arena.get(four))
                .isNull();
        assertThat(six).isNotZero();
        assertThat(arena.get(six))
                .isEqualTo("six");

        assertThat(arena.size())
                .isEqualTo(5);

        assertThat(arena.contains(three))
                .isTrue();

        assertThat(arena.isEmpty())
                .isFalse();

        arena.clear();
        assertThat(arena.size()).isEqualTo(0);
        assertThat(arena.isEmpty()).isTrue();
    }
}
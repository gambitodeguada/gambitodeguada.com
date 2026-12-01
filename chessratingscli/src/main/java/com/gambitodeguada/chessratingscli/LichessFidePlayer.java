package com.gambitodeguada.chessratingscli;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/**
 * Response of the Lichess FIDE API: {@code GET https://lichess.org/api/fide/player/{id}}.
 */
@Serdeable
public record LichessFidePlayer(String name, @Nullable Integer standard, @Nullable Integer rapid, @Nullable Integer blitz) {
}

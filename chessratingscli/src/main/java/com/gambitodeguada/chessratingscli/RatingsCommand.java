package com.gambitodeguada.chessratingscli;

import io.micronaut.configuration.picocli.PicocliRunner;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientException;
import jakarta.inject.Inject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import picocli.CommandLine.Command;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Command(name = "chessratings", description = "Fetches the Club Players FIDE ratings and outputs them in a markdown table",
        mixinStandardHelpOptions = true)
public class RatingsCommand implements Runnable {
    private static final Comparator<FidePlayer> COMPARATOR = (o1, o2) -> {
        int comparison = compareRatings(o1.rating(), o2.rating());
        if (comparison != 0) {
            return comparison;
        }
        comparison = compareRatings(o1.rapidRating(), o2.rapidRating());
        if (comparison != 0) {
            return comparison;
        }
        return compareRatings(o1.blitzRating(), o2.blitzRating());
    };
    public static final String HTTPS_RATINGS_FIDE_COM = "https://ratings.fide.com";
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(30);
    private static final int MAX_ATTEMPTS = 5;
    private static final Duration RETRY_DELAY = Duration.ofSeconds(5);

    @Inject
    List<ClubPlayer> players;

    public static void main(String[] args) throws Exception {
        // execute (unlike run) reports a non-zero exit code when the command throws, so CI fails visibly
        System.exit(PicocliRunner.execute(RatingsCommand.class, args));
    }

    public void run() {
        List<FidePlayer> ratedPlayers = fetchPlayerRatings(players);
        ratedPlayers.sort(COMPARATOR);
        String output = """
    ---
    layout: page
    title: Jugadores
    ---

    """ + markdownTable(ratedPlayers);

        try {
            Path outputPath = Paths.get("..").resolve("jugadores.md");
            Files.writeString(outputPath, output);
            System.out.println("Successfully wrote ratings to: " + outputPath.toAbsolutePath());
        } catch (IOException e) {
            System.err.println("Error writing to file: " + e.getMessage());
            throw new RuntimeException(e);
        }
    }

    private List<FidePlayer> fetchPlayerRatings(List<ClubPlayer> players) {
        List<FidePlayer> ratedPlayers = new ArrayList<>();
        for (ClubPlayer player : players.stream().filter(p -> StringUtils.isNotEmpty(p.getFideid())).toList()) {
            ratedPlayers.add(fetchPlayer(player.getFideid()));
        }
        for (ClubPlayer player : players.stream().filter(p -> StringUtils.isEmpty(p.getFideid())).toList()) {
            ratedPlayers.add(new FidePlayer(player.getFullname(), null, null, null, null));
        }
        return ratedPlayers;
    }

    /**
     * ratings.fide.com intermittently stalls or drops connections, so each profile is retried
     * on a fresh client (a new connection) before giving up.
     */
    private FidePlayer fetchPlayer(String fideId) {
        HttpClientException lastFailure = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try (HttpClient httpClient = createHttpClient()) {
                BlockingHttpClient blockingHttpClient = httpClient.toBlocking();
                return parseFidePlayer(blockingHttpClient.retrieve("/profile/" + fideId));
            } catch (HttpClientException e) {
                lastFailure = e;
                System.err.println("Attempt " + attempt + "/" + MAX_ATTEMPTS + " for FIDE ID " + fideId + " failed: " + e.getMessage());
                if (attempt < MAX_ATTEMPTS) {
                    sleep(RETRY_DELAY.multipliedBy(attempt));
                }
            }
        }
        throw new IllegalStateException("Could not fetch the FIDE profile " + fideId + " after " + MAX_ATTEMPTS + " attempts", lastFailure);
    }

    private static HttpClient createHttpClient() {
        DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration();
        configuration.setReadTimeout(READ_TIMEOUT);
        try {
            return HttpClient.create(new URL(HTTPS_RATINGS_FIDE_COM), configuration);
        } catch (MalformedURLException e) {
            throw new RuntimeException(e);
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to retry", e);
        }
    }

    private String markdownTable(List<FidePlayer> players) {
        StringBuilder sb = new StringBuilder();
        sb.append("| # | Name | FIDE ID | Standard Rating | Rapid Rating | Blitz Rating |\n");
        sb.append("|:----:|:----:|:--------:|:----------------:|:-------------:|:-------------:|\n");
        int count = 1;
        for (FidePlayer player : players) {
            sb.append("|")
                    .append(count).append("|")
                    .append(player.name()).append("|")
                    .append(fideIdLink(player)).append("|")
                    .append(player.rating() != null ? player.rating() : "").append("|")
                    .append(player.rapidRating() != null ? player.rapidRating() : "").append("|")
                    .append(player.blitzRating() != null ? player.blitzRating() : "").append("|\n");
            count++;
        }
        return sb.toString();
    }

    private String fideIdLink(FidePlayer player) {
        if (StringUtils.isEmpty(player.fideid())) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("[").append(player.fideid()).append("](https://ratings.fide.com/profile/").append(player.fideid()).append(")");
        return sb.toString();
    }

    public static int compareRatings(Integer o1Rating, Integer o2Rating) {
        if (o1Rating == null && o2Rating == null) {
            return 0;
        }
        if (o1Rating == null) {
            return 1;
        }
        if (o2Rating == null) {
            return -1;
        }
        return o2Rating.compareTo(o1Rating);
    }

    public static FidePlayer parseFidePlayer(String html) {
        Document doc = Jsoup.parse(html);

        // Name and FIDE ID
        String name = extractText(doc, "h1.player-title");
        String fideIdRaw = extractText(doc, "p.profile-info-id");
        String fideId = fideIdRaw.replaceAll("\\D+", ""); // Remove non-digits

        // Ratings (null if "Not rated" or missing)
        Integer standard = parseRating(doc.selectFirst(".profile-standart p"));
        Integer rapid = parseRating(doc.selectFirst(".profile-rapid p"));
        Integer blitz = parseRating(doc.selectFirst(".profile-blitz p"));

        return new FidePlayer(name, standard, fideId, blitz, rapid);
    }

    private static String extractText(Document doc, String selector) {
        Element el = doc.selectFirst(selector);
        return el != null ? el.text().trim() : "";
    }

    private static Integer parseRating(Element el) {
        if (el == null) return null;
        String text = el.text().trim();
        if (text.equalsIgnoreCase("Not rated") || text.isEmpty()) return null;
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

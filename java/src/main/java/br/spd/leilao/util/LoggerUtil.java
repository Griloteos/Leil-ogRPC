package br.spd.leilao.util;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * Utilitário para padronização de logs da aplicação.
 * Formato especificado no projeto: [HH:mm:ss.SSS] [servidor:porta] mensagem
 */
public class LoggerUtil {
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    public static void log(String context, String message) {
        String timestamp = LocalTime.now().format(FORMATTER);
        System.out.printf("[%s] [%s] %s%n", timestamp, context, message);
    }
}

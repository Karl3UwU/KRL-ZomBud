package io.github.karl3uwu.zombud.devtools.http;

import java.io.IOException;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import io.github.karl3uwu.zombud.devtools.HttpServer;

public class StatusHandler implements HttpHandler {
    @Override
    public void handle(HttpExchange exchange) throws IOException {
        HttpServer.logRequest(exchange);
        String response = "ok\n";
        HttpServer.sendResponse(exchange, 200, response);
    }
}

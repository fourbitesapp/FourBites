package com.fourbites.backend.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.fourbites.backend.dto.Coordenadas;
import com.fourbites.backend.util.Texto;

// Descobre a latitude e a longitude de um endereço usando o Nominatim (OpenStreetMap).
@Service
public class NominatimService {

    private static final Logger log = LoggerFactory.getLogger(NominatimService.class);
    private static final long INTERVALO_MINIMO_MS = 1000;

    private static final Set<String> TIPOS_DE_VIA = Set.of(
            "rua", "r", "avenida", "av", "praca", "pca", "travessa", "tv",
            "alameda", "al", "estrada", "rodovia", "largo", "viela", "via");

    private final RestClient nominatim;
    private long ultimaRequisicao = 0;

    public NominatimService(@Value("${app.nominatim.user-agent}") String userAgent) {
        this.nominatim = RestClient.builder()
                .baseUrl("https://nominatim.openstreetmap.org")
                .defaultHeader("User-Agent", userAgent)
                .build();
    }

    public Optional<Coordenadas> buscar(String logradouro, String numero, String bairro,
                                        String cidade, String uf) {
        String local = cidade + ", " + uf + ", Brasil";
        List<String> tentativas = List.of(
                logradouro + ", " + numero + ", " + bairro + ", " + local,
                logradouro + ", " + numero + ", " + local,
                logradouro + ", " + local);
        for (String tentativa : tentativas) {
            Optional<Coordenadas> resultado = consultar(tentativa, logradouro, cidade, uf);
            if (resultado.isPresent()) {
                return resultado;
            }
        }
        return Optional.empty();
    }

    private synchronized Optional<Coordenadas> consultar(String endereco, String logradouro,
                                                         String cidade, String uf) {
        esperarIntervalo();
        try {
            List<Map<String, Object>> resposta = nominatim.get()
                    .uri(uri -> uri.path("/search")
                            .queryParam("q", endereco)
                            .queryParam("format", "jsonv2")
                            .queryParam("addressdetails", 1)
                            .queryParam("limit", 5)
                            .queryParam("countrycodes", "br")
                            .build())
                    .retrieve()
                    .body(new ParameterizedTypeReference<List<Map<String, Object>>>() {
                    });

            if (resposta != null) {
                for (Map<String, Object> lugar : resposta) {
                    if (ficaEm(lugar, cidade, uf) && ficaNaRua(lugar, logradouro)) {
                        return Optional.of(new Coordenadas(
                                arredondar(lugar.get("lat")),
                                arredondar(lugar.get("lon"))));
                    }
                }
            }
            log.warn("Nominatim não achou \"{}\" dentro de {}/{}. Primeiro resultado: {}", endereco, cidade, uf,
                    resposta == null || resposta.isEmpty() ? "nenhum" : resposta.get(0).get("address"));
            return Optional.empty();
        } catch (RestClientException | NumberFormatException e) {
            log.error("Falha ao consultar o Nominatim para: {}", endereco, e);
            return Optional.empty();
        }
    }

    private boolean ficaEm(Map<String, Object> lugar, String cidade, String uf) {
        if (!(lugar.get("address") instanceof Map<?, ?> endereco)) {
            return false;
        }
        Object estado = endereco.get("ISO3166-2-lvl4");
        if (estado != null && !("BR-" + uf.toUpperCase()).equals(estado)) {
            return false;
        }
        String cidadeProcurada = Texto.simplificar(cidade);
        for (Object valor : endereco.values()) {
            if (valor != null && Texto.simplificar(valor.toString()).equals(cidadeProcurada)) {
                return true;
            }
        }
        return false;
    }

    private boolean ficaNaRua(Map<String, Object> lugar, String logradouro) {
        if (!(lugar.get("address") instanceof Map<?, ?> endereco) || endereco.get("road") == null) {
            return false;
        }
        return nomeDaRua(endereco.get("road").toString()).equals(nomeDaRua(logradouro));
    }

    private String nomeDaRua(String rua) {
        String[] partes = Texto.simplificar(rua).replace(".", "").split("\\s+");
        int inicio = partes.length > 1 && TIPOS_DE_VIA.contains(partes[0]) ? 1 : 0;
        return String.join(" ", Arrays.copyOfRange(partes, inicio, partes.length));
    }

    private void esperarIntervalo() {
        long espera = ultimaRequisicao + INTERVALO_MINIMO_MS - System.currentTimeMillis();
        if (espera > 0) {
            try {
                Thread.sleep(espera);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        ultimaRequisicao = System.currentTimeMillis();
    }

    private BigDecimal arredondar(Object valor) {
        return new BigDecimal(String.valueOf(valor)).setScale(6, RoundingMode.HALF_UP);
    }
}
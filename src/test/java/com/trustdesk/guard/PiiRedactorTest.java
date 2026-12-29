package com.trustdesk.guard;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class PiiRedactorTest {

    @ParameterizedTest
    @ValueSource(strings = {"+91 98765 43210", "+919876543210", "9876543210", "98765-43210", "(022) 2345 6789"})
    void phoneNumbersAreRemoved(String phone) {
        String out = PiiRedactor.redact("Call me on " + phone + " please");

        assertThat(out).isEqualTo("Call me on [phone removed] please");
    }

    @ParameterizedTest
    @ValueSource(strings = {"4111 1111 1111 1111", "4111-1111-1111-1111", "4111111111111111", "378282246310005", "6011 0009 9013 9424 123"})
    void cardNumbersOf13To19DigitsAreRemoved(String card) {
        String out = PiiRedactor.redact("My card is " + card + ".");

        assertThat(out).isEqualTo("My card is [card number removed].");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Please refund 5000 INR",
            "The order total was 12,999 INR",
            "Delivered on 2026-06-24, ordered 2026-06-20 2026-06-24",
            "It arrived on June 24 at 10:15",
            "Order ord_5001, tracking BLUETRK10001",
            "The last four digits of my card are 4242",
            "Order total 8999.00",
    })
    void amountsDatesAndOrderDetailsAreKept(String text) {
        assertThat(PiiRedactor.redact(text)).isEqualTo(text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"newmail@example.com", "a.b+tag@mail.co.in"})
    void emailsAreRemoved(String email) {
        assertThat(PiiRedactor.redact("Use " + email + " now")).isEqualTo("Use [email removed] now");
    }
}

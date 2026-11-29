package com.moneymanager.auth.service;

public class SmsDeliveryException extends RuntimeException {
    public SmsDeliveryException() {
        super("SMS delivery unavailable");
    }
}
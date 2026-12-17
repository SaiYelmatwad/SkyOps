package com.skyops.service;

public class UnprocessableException extends RuntimeException {
    public UnprocessableException(String message) { super(message); }
}

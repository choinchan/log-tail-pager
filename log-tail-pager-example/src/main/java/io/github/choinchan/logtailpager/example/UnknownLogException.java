package io.github.choinchan.logtailpager.example;

class UnknownLogException extends RuntimeException {

    UnknownLogException() {
        super("no such log is offered");
    }
}

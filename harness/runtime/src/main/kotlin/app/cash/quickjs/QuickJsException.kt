package app.cash.quickjs

// quickjs-java's exception for a script that throws or doesn't parse; the message is the JS error's
// ("TypeError: x is not a function"), the JS stack trace (when known) goes in as a second line.
class QuickJsException : RuntimeException {
    constructor(detailMessage: String) : super(detailMessage)
    constructor(detailMessage: String, jsStackTrace: String?) :
        super(if (jsStackTrace.isNullOrBlank()) detailMessage else "$detailMessage\n$jsStackTrace")
}

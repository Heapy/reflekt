package library

import markers.LintHint

@Retention(AnnotationRetention.BINARY)
annotation class Visible

@Retention(AnnotationRetention.SOURCE)
annotation class Local

interface Base

@Visible @LintHint @Local
class Service : Base

@LintHint @markers.BinaryHint
class Retained

package com.example.parity

/**
 * Declares which tool ID(s) from tool_parity.json / the live registry a contract test asserts.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION)
annotation class Covers(vararg val tools: String)

package com.example.datapad.runner

import com.example.datapad.code.Dialect

/**
 * Arduino C and Micro Java: one interpreter for both. Not the whole of either
 * language (no pointers, templates, generics or libraries), but what sketches
 * and small MIDlet-style programs use. Types are checked while the program is
 * read, so integers divide as integers and characters print as characters.
 * The parser is [CCompiler], the built-in functions [CLibrary]. Pure, tested.
 */
class CLike(private val env: Env, private val dialect: Dialect) {

    /** @throws RunError, [Halt] */
    fun run(source: String) {
        val tokens = CLexer.lex(source)
        val compiler = CCompiler(env, dialect, tokens)
        try {
            compiler.compile()
        } catch (e: RunError) {
            throw RunError("${e.message} IN LINE ${compiler.line}")
        } catch (_: StackOverflowError) {
            throw RunError("TOO DEEP IN LINE ${compiler.line}")
        }
        try {
            compiler.start()
        } catch (e: RunError) {
            throw RunError("${e.message} IN LINE ${compiler.running}")
        } catch (_: StackOverflowError) {
            throw RunError("TOO DEEP IN LINE ${compiler.running}")
        } catch (_: EndProgram) {
            // exit()
        } catch (e: ClassCastException) {
            throw RunError("WRONG TYPE IN LINE ${compiler.running}")
        } catch (e: NullPointerException) {
            throw RunError("NULL IN LINE ${compiler.running}")
        }
    }
}

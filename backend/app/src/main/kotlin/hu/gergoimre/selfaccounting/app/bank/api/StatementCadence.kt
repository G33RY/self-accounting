package hu.gergoimre.selfaccounting.app.bank.api

/** How often an account's statement is due: Revolut's monthly upload, or BinX's export once a quarter. */
enum class StatementCadence { MONTHLY, QUARTERLY }

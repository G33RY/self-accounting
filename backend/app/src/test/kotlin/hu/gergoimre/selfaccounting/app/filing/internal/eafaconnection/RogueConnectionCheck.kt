package hu.gergoimre.selfaccounting.app.filing.internal.eafaconnection

import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaPreparationAccess

// A deliberately broken class for EafaArchitectureTest: a connection check that could reach the
// operations that upload and finalize a return. It lives in test sources only and is never a Spring bean.

/** A connection check holding the preparing client. */
class RogueConnectionCheck(
    val access: EafaPreparationAccess,
)

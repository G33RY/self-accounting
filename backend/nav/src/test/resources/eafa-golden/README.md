# eÁFA golden XML

Our own XML with invented data. Each file reproduces the case and the coding of one NAV sample from
the eVAT repository (github.com/nav-gov-hu/eVAT, commit `7966acdd6104403f635046f486e97ef759ca9dde`), named in its first comment; no NAV
file is copied. `EafaXmlWriterTest` compares the writer's output with these files element by
element (comments and indentation are ignored) and validates it against the XSDs in
`src/main/resources/xsd/ear`.

The optional comparison with NAV's own sample files is `EafaNavSamplesTest` (tag
`nav-samples`, off by default; set `EAFA_NAV_SAMPLES_DIR` to a checkout's `eVAT-M2M` folder and
run with `-PnavSamples`).

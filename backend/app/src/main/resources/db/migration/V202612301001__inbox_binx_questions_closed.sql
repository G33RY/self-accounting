-- The quarterly "was there any movement on BinX?" question is replaced by the quarterly export reminder:
-- one still open would never be answered. Answered ones stay, so the history and the calendar's old
-- quarters still read them.
update question
set status     = 'CANCELLED',
    updated_at = now()
where kind = 'BINX_ACTIVITY'
  and status = 'OPEN';

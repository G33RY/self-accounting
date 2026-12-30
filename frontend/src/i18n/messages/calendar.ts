import type { Catalog } from '../catalog'

/** The Calendar page (ObligationsView). Obligation names are in the labels catalog (`obligationKind`). */
export const en = {
  intro: 'Filing and payment deadlines, moved to working days.',
  showPast: 'Include the past year',
  emptyTitle: 'No deadlines in this period',
  emptyBody: 'Deadlines are calculated from the taxpayer profile. Without a profile there is no calendar.',
  profile: 'Profile',
  groups: {
    overdue: 'Overdue, not done yet',
    upcoming: 'Next deadlines',
    past: 'Done',
  },
  provisional: 'Provisional deadline',
  notPrepared: 'Not prepared yet',
  done: {
    chip: 'Done',
    reason: 'Done: {reason}',
    mark: 'Mark as done',
    formLabel: 'Mark as done: {title}',
    reasonLabel: 'How was it done?',
    reasonPlaceholder: 'e.g. submitted in ÁNYK on 12 May',
    reasonRequired: 'Say how it was done.',
    save: 'Mark done',
    marked: 'Marked as done.',
    undo: 'Not done after all',
    undone: 'Marked as not done.',
  },
}

export const hu: Catalog<typeof en> = {
  intro: 'Bevallási és fizetési határidők, munkanapra igazítva.',
  showPast: 'Az elmúlt egy év is',
  emptyTitle: 'Nincs határidő ebben az időszakban',
  emptyBody: 'A határidőket az adózói profilból számolja a rendszer. Ha nincs profil, nincs naptár sem.',
  profile: 'Profil',
  groups: {
    overdue: 'Lejárt, még nincs kész',
    upcoming: 'Következő határidők',
    past: 'Teljesítve',
  },
  provisional: 'Előzetes határidő',
  notPrepared: 'Még nem készült el',
  done: {
    chip: 'Kész',
    reason: 'Kész: {reason}',
    mark: 'Megjelölés késznek',
    formLabel: 'Megjelölés késznek: {title}',
    reasonLabel: 'Hogyan teljesült?',
    reasonPlaceholder: 'pl. május 12-én beküldve az ÁNYK-ban',
    reasonRequired: 'Írd le, hogyan teljesült.',
    save: 'Késznek jelölöm',
    marked: 'Késznek jelölve.',
    undo: 'Mégsem kész',
    undone: 'Visszaállítva: nincs kész.',
  },
}

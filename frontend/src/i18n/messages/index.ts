import type { Catalog } from '../catalog'
import * as alerts from './alerts'
import * as assets from './assets'
import * as bank from './bank'
import * as calendar from './calendar'
import * as common from './common'
import * as dashboard from './dashboard'
import * as documents from './documents'
import * as filings from './filings'
import * as form from './form'
import * as invoice from './invoice'
import * as partners from './partners'
import * as issues from './issues'
import * as labels from './labels'
import * as profile from './profile'
import * as questions from './questions'
import * as reference from './reference'
import * as settings from './settings'
import * as upload from './upload'

/** One area per file; each file keeps its English and Hungarian side by side. */
export const en = {
  common: common.en,
  form: form.en,
  labels: labels.en,
  issues: issues.en,
  dashboard: dashboard.en,
  questions: questions.en,
  filings: filings.en,
  documents: documents.en,
  upload: upload.en,
  invoice: invoice.en,
  partners: partners.en,
  assets: assets.en,
  bank: bank.en,
  calendar: calendar.en,
  alerts: alerts.en,
  settings: settings.en,
  profile: profile.en,
  reference: reference.en,
}

export const hu: Catalog<typeof en> = {
  common: common.hu,
  form: form.hu,
  labels: labels.hu,
  issues: issues.hu,
  dashboard: dashboard.hu,
  questions: questions.hu,
  filings: filings.hu,
  documents: documents.hu,
  upload: upload.hu,
  invoice: invoice.hu,
  partners: partners.hu,
  assets: assets.hu,
  bank: bank.hu,
  calendar: calendar.hu,
  alerts: alerts.hu,
  settings: settings.hu,
  profile: profile.hu,
  reference: reference.hu,
}

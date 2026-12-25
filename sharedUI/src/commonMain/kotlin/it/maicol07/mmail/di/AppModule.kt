package it.maicol07.mmail.di

import it.maicol07.mmail.data.AccountMailProvider
import it.maicol07.mmail.data.CombinedMailProvider
import it.maicol07.mmail.data.MailProvider
import it.maicol07.mmail.data.MailboxCache
import it.maicol07.mmail.data.ProviderRegistry
import it.maicol07.mmail.ui.views.mailbox.MailboxViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

fun appModule(provider: MailProvider, cache: MailboxCache, refreshOnStart: Boolean) = module {
    single<MailProvider> { provider }
    single { cache }
    single { (provider as? CombinedMailProvider)?.registry ?: ProviderRegistry(listOfNotNull(provider as? AccountMailProvider)) }
    viewModel { MailboxViewModel(get(), get(), refreshOnStart) }
}

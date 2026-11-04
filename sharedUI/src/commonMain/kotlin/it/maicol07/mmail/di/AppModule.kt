package it.maicol07.mmail.di

import it.maicol07.mmail.data.AccountMailProvider
import it.maicol07.mmail.data.MailProvider
import it.maicol07.mmail.data.ProviderRegistry
import it.maicol07.mmail.ui.views.mailbox.MailboxViewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

fun appModule(provider: MailProvider) = module {
    single<MailProvider> { provider }
    single { ProviderRegistry(listOfNotNull(provider as? AccountMailProvider)) }
    viewModelOf(::MailboxViewModel)
}

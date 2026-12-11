/**
 * SPDX-FileCopyrightText: (c) 2026 Liferay, Inc. https://liferay.com
 * SPDX-License-Identifier: LGPL-2.1-or-later OR LicenseRef-Liferay-DXP-EULA-2.0.0-2023-06
 */

package com.liferay.portal.security.fips.internal.security.pwd;

import com.liferay.petra.string.StringPool;
import com.liferay.portal.kernel.dao.orm.ActionableDynamicQuery;
import com.liferay.portal.kernel.dao.orm.DynamicQuery;
import com.liferay.portal.kernel.dao.orm.OrderFactoryUtil;
import com.liferay.portal.kernel.dao.orm.ProjectionFactoryUtil;
import com.liferay.portal.kernel.dao.orm.RestrictionsFactoryUtil;
import com.liferay.portal.kernel.exception.PortalException;
import com.liferay.portal.kernel.model.PasswordTracker;
import com.liferay.portal.kernel.model.User;
import com.liferay.portal.kernel.model.UserConstants;
import com.liferay.portal.kernel.security.fips.FIPSAuditEvent;
import com.liferay.portal.kernel.security.fips.FIPSAuditUtil;
import com.liferay.portal.kernel.security.fips.FIPSModeValidator;
import com.liferay.portal.kernel.security.pwd.PasswordEncryptor;
import com.liferay.portal.kernel.service.PasswordTrackerLocalService;
import com.liferay.portal.kernel.service.UserLocalService;
import com.liferay.portal.kernel.transaction.Propagation;
import com.liferay.portal.kernel.transaction.TransactionConfig;
import com.liferay.portal.kernel.transaction.TransactionInvokerUtil;
import com.liferay.portal.kernel.util.PwdGenerator;
import com.liferay.portal.kernel.util.StringUtil;
import com.liferay.portal.kernel.util.Validator;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * @author Manuele Castro
 */
public class PlaintextPasswordHasher {

	public PlaintextPasswordHasher(
		PasswordTrackerLocalService passwordTrackerLocalService,
		UserLocalService userLocalService) {

		_passwordTrackerLocalService = passwordTrackerLocalService;
		_userLocalService = userLocalService;
	}

	public long getPlaintextPasswordsCount(long companyId) {
		return _userLocalService.dynamicQueryCount(
			_getPlaintextPasswordsDynamicQuery(companyId));
	}

	public void hashPlaintextPasswords(long companyId, long endTime)
		throws Throwable {

		long deletedPasswordTrackersCount = TransactionInvokerUtil.invoke(
			_transactionConfig, () -> _deletePasswordTrackers(companyId));

		AtomicLong hashedPasswordsCount = new AtomicLong();
		AtomicLong replacedPasswordsCount = new AtomicLong();

		try {
			long lastUserId = 0;

			while (System.currentTimeMillis() < endTime) {
				List<Long> userIds = _getUserIds(companyId, lastUserId);

				if (userIds.isEmpty()) {
					break;
				}

				for (long userId : userIds) {
					_hashPlaintextPassword(
						hashedPasswordsCount, replacedPasswordsCount, userId);
				}

				lastUserId = userIds.get(userIds.size() - 1);
			}
		}
		finally {
			_writeFIPSAuditEvent(
				companyId, deletedPasswordTrackersCount,
				hashedPasswordsCount.get(), replacedPasswordsCount.get());
		}
	}

	private long _deletePasswordTrackers(long companyId)
		throws PortalException {

		ActionableDynamicQuery actionableDynamicQuery =
			_passwordTrackerLocalService.getActionableDynamicQuery();

		actionableDynamicQuery.setAddCriteriaMethod(
			dynamicQuery -> dynamicQuery.add(
				RestrictionsFactoryUtil.like(
					"password", _PASSWORD_PREFIX_NONE + StringPool.PERCENT)));
		actionableDynamicQuery.setCompanyId(companyId);
		actionableDynamicQuery.setPerformActionMethod(
			(PasswordTracker passwordTracker) ->
				_passwordTrackerLocalService.deletePasswordTracker(
					passwordTracker));

		long passwordTrackersCount = actionableDynamicQuery.performCount();

		actionableDynamicQuery.performActions();

		return passwordTrackersCount;
	}

	private String _getPlaintextPassword(User user) {
		if (user == null) {
			return null;
		}

		String password = user.getPassword();

		if (!user.isPasswordEncrypted()) {
			return password;
		}

		if (StringUtil.startsWith(password, _PASSWORD_PREFIX_NONE)) {
			return password.substring(_PASSWORD_PREFIX_NONE.length());
		}

		return null;
	}

	private DynamicQuery _getPlaintextPasswordsDynamicQuery(long companyId) {
		DynamicQuery dynamicQuery = _userLocalService.dynamicQuery();

		dynamicQuery.add(RestrictionsFactoryUtil.eq("companyId", companyId));
		dynamicQuery.add(RestrictionsFactoryUtil.isNotNull("password"));
		dynamicQuery.add(
			RestrictionsFactoryUtil.or(
				RestrictionsFactoryUtil.eq("passwordEncrypted", false),
				RestrictionsFactoryUtil.like(
					"password", _PASSWORD_PREFIX_NONE + StringPool.PERCENT)));
		dynamicQuery.add(
			RestrictionsFactoryUtil.ne("type", UserConstants.TYPE_GUEST));

		return dynamicQuery;
	}

	private List<Long> _getUserIds(long companyId, long previousUserId) {
		DynamicQuery dynamicQuery = _getPlaintextPasswordsDynamicQuery(
			companyId);

		dynamicQuery.add(RestrictionsFactoryUtil.gt("userId", previousUserId));
		dynamicQuery.addOrder(OrderFactoryUtil.asc("userId"));
		dynamicQuery.setProjection(ProjectionFactoryUtil.property("userId"));

		return _userLocalService.dynamicQuery(dynamicQuery, 0, _BATCH_SIZE);
	}

	private void _hashPlaintextPassword(
			AtomicLong hashedPasswordsCount, AtomicLong replacedPasswordsCount,
			long userId)
		throws PortalException {

		try {
			TransactionInvokerUtil.invoke(
				_transactionConfig,
				() -> {
					User user = _userLocalService.fetchUser(userId);

					String password = _getPlaintextPassword(user);

					if (password == null) {

						// Hashed after the query, by a sign-in for example

						return null;
					}

					AtomicLong passwordsCount = hashedPasswordsCount;

					if (Validator.isNull(password) ||
						FIPSModeValidator.isNotAllowedPassword(password)) {

						password = PwdGenerator.getPassword(20);
						passwordsCount = replacedPasswordsCount;
					}

					_userLocalService.updatePassword(
						userId, password, password, user.isPasswordReset(),
						true);

					passwordsCount.incrementAndGet();

					return null;
				});
		}
		catch (Throwable throwable) {
			throw new PortalException(
				"Unable to hash the plaintext password of user " + userId,
				throwable);
		}
	}

	private void _writeFIPSAuditEvent(
		long companyId, long deletedPasswordTrackersCount,
		long hashedPasswordsCount, long replacedPasswordsCount) {

		if ((deletedPasswordTrackersCount == 0) &&
			(hashedPasswordsCount == 0) && (replacedPasswordsCount == 0)) {

			return;
		}

		FIPSAuditEvent fipsAuditEvent = new FIPSAuditEvent(
			"plaintext-passwords-hashed", FIPSAuditEvent.Severity.INFO);

		fipsAuditEvent.put("company-id", companyId);
		fipsAuditEvent.put(
			"deleted-password-trackers-count", deletedPasswordTrackersCount);
		fipsAuditEvent.put("hashed-passwords-count", hashedPasswordsCount);
		fipsAuditEvent.put("replaced-passwords-count", replacedPasswordsCount);

		FIPSAuditUtil.write(fipsAuditEvent);
	}

	private static final int _BATCH_SIZE = 100;

	private static final String _PASSWORD_PREFIX_NONE =
		"{" + PasswordEncryptor.TYPE_NONE + "}";

	private static final TransactionConfig _transactionConfig =
		TransactionConfig.Factory.create(
			Propagation.REQUIRED, new Class<?>[] {Exception.class});

	private final PasswordTrackerLocalService _passwordTrackerLocalService;
	private final UserLocalService _userLocalService;

}